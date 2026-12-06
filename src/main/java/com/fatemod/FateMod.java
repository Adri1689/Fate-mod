package com.fatemod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.lwjgl.glfw.GLFW;

import com.mojang.brigadier.arguments.StringArgumentType;

import io.netty.buffer.ByteBuf;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.projectile.ThrownTrident;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Fate: Guerra del Santo Grial. Todo el mod en un único archivo.
 * Servants incluidos: Artoria (Saber) y Gilgamesh (Archer).
 */
@Mod(FateMod.MODID)
public class FateMod {
    public static final String MODID = "fatemod";

    public FateMod(IEventBus modBus) {
        ModItems.register(modBus);
        modBus.addListener(Network::register);
        Events.register();
        if (FMLEnvironment.dist == Dist.CLIENT) {
            ClientSetup.init(modBus);
        }
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MODID, path);
    }

    // =====================================================================
    // SERVANTS
    // =====================================================================
    public enum Servant {
        ARTORIA("artoria"),
        GILGAMESH("gilgamesh");

        public final String id;

        Servant(String id) { this.id = id; }

        public static Servant byId(String id) {
            for (Servant s : values()) {
                if (s.id.equals(id)) return s;
            }
            return null;
        }
    }

    // =====================================================================
    // DATOS DEL JUGADOR (maná, Sellos de Comando, Servant)
    // =====================================================================
    public static final class FateData {
        public static final int MAX_MANA = 200;
        public static final int START_SEALS = 3;
        public static final String KEY = "fate_data";

        private FateData() {}

        public static CompoundTag tag(Player p) {
            CompoundTag root = p.getPersistentData();
            if (!root.contains(KEY)) {
                CompoundTag t = new CompoundTag();
                t.putInt("mana", MAX_MANA);
                t.putInt("seals", START_SEALS);
                t.putString("servant", "none");
                root.put(KEY, t);
            }
            return root.getCompound(KEY);
        }

        public static int mana(Player p) { return tag(p).getInt("mana"); }
        public static int seals(Player p) { return tag(p).getInt("seals"); }
        public static String servant(Player p) { return tag(p).getString("servant"); }

        public static void setMana(Player p, int v) { tag(p).putInt("mana", Math.max(0, Math.min(MAX_MANA, v))); }
        public static void setSeals(Player p, int v) { tag(p).putInt("seals", Math.max(0, v)); }
        public static void setServant(Player p, String id) { tag(p).putString("servant", id); }

        public static void reset(Player p) {
            setMana(p, MAX_MANA);
            setSeals(p, START_SEALS);
            setServant(p, "none");
        }
    }

    /** Copia en el cliente de los datos del jugador, solo para dibujar el HUD. */
    public static final class ClientData {
        public static int mana = 0;
        public static int seals = 0;
        public static String servant = "none";

        private ClientData() {}
    }

    // =====================================================================
    // RED
    // =====================================================================
    public static final class Network {
        private Network() {}

        /** Servidor -> cliente: maná, sellos y servant actuales. */
        public record SyncPayload(int mana, int seals, String servant) implements CustomPacketPayload {
            public static final Type<SyncPayload> TYPE = new Type<>(FateMod.id("sync"));
            public static final StreamCodec<ByteBuf, SyncPayload> CODEC = StreamCodec.composite(
                    ByteBufCodecs.VAR_INT, SyncPayload::mana,
                    ByteBufCodecs.VAR_INT, SyncPayload::seals,
                    ByteBufCodecs.STRING_UTF8, SyncPayload::servant,
                    SyncPayload::new);

            @Override
            public Type<? extends CustomPacketPayload> type() { return TYPE; }
        }

        /** Cliente -> servidor: 0, 1, 2 = habilidades; 3 = Sello de Comando. */
        public record AbilityPayload(int slot) implements CustomPacketPayload {
            public static final Type<AbilityPayload> TYPE = new Type<>(FateMod.id("ability"));
            public static final StreamCodec<ByteBuf, AbilityPayload> CODEC = StreamCodec.composite(
                    ByteBufCodecs.VAR_INT, AbilityPayload::slot,
                    AbilityPayload::new);

            @Override
            public Type<? extends CustomPacketPayload> type() { return TYPE; }
        }

        public static void register(RegisterPayloadHandlersEvent event) {
            PayloadRegistrar r = event.registrar("1");
            r.playToClient(SyncPayload.TYPE, SyncPayload.CODEC, (payload, ctx) -> ctx.enqueueWork(() -> {
                ClientData.mana = payload.mana();
                ClientData.seals = payload.seals();
                ClientData.servant = payload.servant();
            }));
            r.playToServer(AbilityPayload.TYPE, AbilityPayload.CODEC, (payload, ctx) -> ctx.enqueueWork(() -> {
                if (ctx.player() instanceof ServerPlayer sp) {
                    Abilities.use(sp, payload.slot());
                }
            }));
        }

        public static void sync(ServerPlayer p) {
            PacketDistributor.sendToPlayer(p, new SyncPayload(FateData.mana(p), FateData.seals(p), FateData.servant(p)));
        }
    }

    // =====================================================================
    // HABILIDADES (solo servidor)
    // =====================================================================
    public static final class Abilities {
        private Abilities() {}

        private static final Map<UUID, long[]> COOLDOWNS = new HashMap<>();

        // Índices: [ARTORIA, GILGAMESH][habilidad 0, 1, 2 = Noble Phantasm]
        private static final int[][] COST = { {30, 25, 100}, {25, 40, 120} };
        private static final int[][] COOLDOWN_TICKS = { {400, 160, 1200}, {400, 300, 1600} };

        // ---- tareas con retraso (para Gate of Babylon y la carga de Enuma Elish)
        private static final class Pending {
            int delay;
            final Runnable run;
            Pending(int delay, Runnable run) { this.delay = delay; this.run = run; }
        }

        private static final List<Pending> PENDING = new ArrayList<>();

        public static void schedule(int delayTicks, Runnable r) {
            PENDING.add(new Pending(Math.max(1, delayTicks), r));
        }

        public static void tickPending() {
            if (PENDING.isEmpty()) return;
            List<Runnable> due = new ArrayList<>();
            Iterator<Pending> it = PENDING.iterator();
            while (it.hasNext()) {
                Pending t = it.next();
                if (--t.delay <= 0) {
                    due.add(t.run);
                    it.remove();
                }
            }
            for (Runnable r : due) r.run();
        }

        public static void forget(UUID id) { COOLDOWNS.remove(id); }

        private static void msg(ServerPlayer p, String key, Object... args) {
            p.displayClientMessage(Component.translatable(key, args), true);
        }

        public static void use(ServerPlayer p, int slot) {
            if (slot == 3) { useSeal(p); return; }
            if (slot < 0 || slot > 2) return;

            Servant s = Servant.byId(FateData.servant(p));
            if (s == null) { msg(p, "msg.fatemod.no_servant"); return; }

            ServerLevel l = p.serverLevel();
            long now = l.getGameTime();
            long[] cds = COOLDOWNS.computeIfAbsent(p.getUUID(), k -> new long[3]);
            if (cds[slot] > now) { msg(p, "msg.fatemod.cooldown", (cds[slot] - now + 19) / 20); return; }

            int cost = COST[s.ordinal()][slot];
            if (FateData.mana(p) < cost) { msg(p, "msg.fatemod.no_mana", cost); return; }

            boolean ok = switch (s) {
                case ARTORIA -> artoria(p, l, slot);
                case GILGAMESH -> gilgamesh(p, l, slot);
            };
            if (!ok) return;

            FateData.setMana(p, FateData.mana(p) - cost);
            cds[slot] = now + COOLDOWN_TICKS[s.ordinal()][slot];
            msg(p, "skill.fatemod." + s.id + "." + slot);
            Network.sync(p);
        }

        private static void useSeal(ServerPlayer p) {
            if (Servant.byId(FateData.servant(p)) == null) { msg(p, "msg.fatemod.no_servant"); return; }
            int seals = FateData.seals(p);
            if (seals <= 0) { msg(p, "msg.fatemod.no_seals"); return; }

            FateData.setSeals(p, seals - 1);
            FateData.setMana(p, FateData.MAX_MANA);
            COOLDOWNS.remove(p.getUUID());
            p.setHealth(p.getMaxHealth());
            p.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 600, 1));

            ServerLevel l = p.serverLevel();
            l.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, p.getX(), p.getY() + 1, p.getZ(), 40, 0.5, 0.8, 0.5, 0.3);
            l.playSound(null, p.blockPosition(), SoundEvents.TOTEM_USE, SoundSource.PLAYERS, 1f, 1f);
            msg(p, "msg.fatemod.seal_used", FateData.seals(p));
            Network.sync(p);
        }

        // ------------------------------------------------ ARTORIA (SABER)
        private static boolean artoria(ServerPlayer p, ServerLevel l, int slot) {
            switch (slot) {
                case 0 -> { // Aire Invisible: golpes más fuertes y resistencia
                    p.addEffect(new MobEffectInstance(MobEffects.DAMAGE_BOOST, 300, 1));
                    p.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 300, 0));
                    l.sendParticles(ParticleTypes.CLOUD, p.getX(), p.getY() + 1, p.getZ(), 30, 0.5, 0.8, 0.5, 0.05);
                    l.playSound(null, p.blockPosition(), SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, 1f, 1.5f);
                }
                case 1 -> { // Descarga de maná: impulso hacia delante
                    Vec3 look = p.getLookAngle();
                    p.setDeltaMovement(look.x * 2.2, Math.max(look.y * 2.2, 0.25), look.z * 2.2);
                    p.hurtMarked = true;
                    p.fallDistance = 0;
                    l.sendParticles(ParticleTypes.FLAME, p.getX(), p.getY() + 0.5, p.getZ(), 25, 0.3, 0.3, 0.3, 0.1);
                    l.playSound(null, p.blockPosition(), SoundEvents.FIRECHARGE_USE, SoundSource.PLAYERS, 1f, 1f);
                }
                default -> { // Excalibur
                    l.playSound(null, p.blockPosition(), SoundEvents.LIGHTNING_BOLT_THUNDER, SoundSource.PLAYERS, 2f, 1.5f);
                    beam(p, l, 40, 1.2, 40f, ParticleTypes.END_ROD);
                }
            }
            return true;
        }

        // ------------------------------------------------ GILGAMESH (ARCHER)
        private static boolean gilgamesh(ServerPlayer p, ServerLevel l, int slot) {
            switch (slot) {
                case 0 -> { // Carisma del Rey de los Héroes
                    p.addEffect(new MobEffectInstance(MobEffects.DAMAGE_BOOST, 300, 0));
                    p.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SPEED, 300, 0));
                    p.addEffect(new MobEffectInstance(MobEffects.DIG_SPEED, 300, 1));
                    l.sendParticles(ParticleTypes.END_ROD, p.getX(), p.getY() + 1, p.getZ(), 40, 0.5, 0.9, 0.5, 0.05);
                    l.sendParticles(ParticleTypes.FLAME, p.getX(), p.getY() + 1, p.getZ(), 20, 0.5, 0.9, 0.5, 0.05);
                    l.playSound(null, p.blockPosition(), SoundEvents.BEACON_POWER_SELECT, SoundSource.PLAYERS, 1f, 1.2f);
                }
                case 1 -> { // Gate of Babylon: portales dorados que disparan armas al objetivo
                    Vec3 look = p.getLookAngle();
                    Vec3 aim = rayTarget(p, l, 50);
                    Vec3 cross = look.cross(new Vec3(0, 1, 0));
                    Vec3 right = cross.lengthSqr() < 1e-4 ? new Vec3(1, 0, 0) : cross.normalize();
                    Vec3 base = p.getEyePosition().subtract(look.scale(1.0)).add(0, 1.2, 0);
                    for (int i = 0; i < 12; i++) {
                        final int n = i;
                        double side = (l.random.nextDouble() - 0.5) * 7;
                        double up = l.random.nextDouble() * 2.5;
                        Vec3 gate = base.add(right.scale(side)).add(0, up, 0);
                        schedule(i * 3 + 1, () -> fireFromGate(p, l, gate, aim, n));
                    }
                    l.playSound(null, p.blockPosition(), SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, 1.5f, 0.6f);
                }
                default -> { // Enuma Elish: carga de 1 segundo y rayo devastador
                    l.playSound(null, p.blockPosition(), SoundEvents.BEACON_POWER_SELECT, SoundSource.PLAYERS, 2f, 0.5f);
                    for (int i = 0; i < 20; i += 4) {
                        schedule(i + 1, () -> {
                            if (p.isAlive() && !p.isRemoved()) {
                                l.sendParticles(ParticleTypes.FLAME, p.getX(), p.getY() + 1.2, p.getZ(), 30, 1.2, 1.2, 1.2, 0.15);
                                l.sendParticles(ParticleTypes.END_ROD, p.getX(), p.getY() + 1.2, p.getZ(), 20, 1.0, 1.0, 1.0, 0.1);
                            }
                        });
                    }
                    schedule(20, () -> {
                        if (!p.isAlive() || p.isRemoved()) return;
                        l.playSound(null, p.blockPosition(), SoundEvents.LIGHTNING_BOLT_THUNDER, SoundSource.PLAYERS, 3f, 0.6f);
                        beam(p, l, 60, 2.8, 60f, ParticleTypes.FLAME);
                    });
                }
            }
            return true;
        }

        private static void fireFromGate(ServerPlayer p, ServerLevel l, Vec3 gate, Vec3 aim, int n) {
            if (!p.isAlive() || p.isRemoved()) return;
            l.sendParticles(ParticleTypes.END_ROD, gate.x, gate.y, gate.z, 15, 0.3, 0.3, 0.3, 0.02);
            l.sendParticles(ParticleTypes.FLAME, gate.x, gate.y, gate.z, 8, 0.25, 0.25, 0.25, 0.02);
            l.playSound(null, gate.x, gate.y, gate.z, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 1f, 1.5f);

            Vec3 dir = aim.subtract(gate).normalize();
            if (n % 3 == 2) {
                ThrownTrident t = new ThrownTrident(l, p, new ItemStack(Items.TRIDENT));
                t.setPos(gate.x, gate.y, gate.z);
                t.pickup = AbstractArrow.Pickup.DISALLOWED;
                t.shoot(dir.x, dir.y, dir.z, 3.0f, 1.0f);
                l.addFreshEntity(t);
            } else {
                arrow(p, l, gate, dir, 3.5f, 12.0, 1.5f);
            }
        }

        // ------------------------------------------------ UTILIDADES
        private static void beam(ServerPlayer p, ServerLevel l, double range, double radius, float damage, ParticleOptions particle) {
            Vec3 eye = p.getEyePosition();
            Vec3 dir = p.getLookAngle();
            Set<LivingEntity> hit = new HashSet<>();
            int count = 3 + (int) (radius * 3);
            double spread = radius * 0.4;
            for (double d = 1; d <= range; d += 0.5) {
                Vec3 pos = eye.add(dir.scale(d));
                BlockPos bp = BlockPos.containing(pos);
                if (!l.getBlockState(bp).getCollisionShape(l, bp).isEmpty()) break;
                l.sendParticles(particle, pos.x, pos.y, pos.z, count, spread, spread, spread, 0);
                for (LivingEntity target : l.getEntitiesOfClass(LivingEntity.class, new AABB(pos, pos).inflate(radius), t -> t != p && t.isAlive())) {
                    if (hit.add(target)) {
                        target.hurt(l.damageSources().playerAttack(p), damage);
                    }
                }
            }
        }

        private static Vec3 rayTarget(ServerPlayer p, ServerLevel l, double range) {
            Vec3 eye = p.getEyePosition();
            Vec3 end = eye.add(p.getLookAngle().scale(range));
            BlockHitResult r = l.clip(new ClipContext(eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
            return r.getLocation();
        }

        private static void arrow(ServerPlayer p, ServerLevel l, Vec3 pos, Vec3 dir, float speed, double damage, float inaccuracy) {
            Arrow a = new Arrow(EntityType.ARROW, l);
            a.setPos(pos.x, pos.y, pos.z);
            a.setOwner(p);
            a.setBaseDamage(damage);
            a.pickup = AbstractArrow.Pickup.DISALLOWED;
            a.shoot(dir.x, dir.y, dir.z, speed, inaccuracy);
            l.addFreshEntity(a);
        }
    }

    // =====================================================================
    // ITEMS
    // =====================================================================
    public static final class ModItems {
        private ModItems() {}

        public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MODID);
        public static final DeferredRegister<CreativeModeTab> TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MODID);

        /** Catalizador de Artoria: la vaina Avalon. */
        public static final DeferredHolder<Item, CatalystItem> AVALON_CATALYST = ITEMS.register("avalon_catalyst",
                () -> new CatalystItem(new Item.Properties().stacksTo(16).rarity(Rarity.EPIC), Servant.ARTORIA));

        /** Catalizador de Gilgamesh: la muda de piel de serpiente. */
        public static final DeferredHolder<Item, CatalystItem> SNAKE_CATALYST = ITEMS.register("snake_catalyst",
                () -> new CatalystItem(new Item.Properties().stacksTo(16).rarity(Rarity.EPIC), Servant.GILGAMESH));

        public static final DeferredHolder<CreativeModeTab, CreativeModeTab> TAB = TABS.register("main",
                () -> CreativeModeTab.builder()
                        .title(Component.translatable("itemGroup.fatemod"))
                        .icon(() -> new ItemStack(AVALON_CATALYST.get()))
                        .displayItems((params, out) -> {
                            out.accept(AVALON_CATALYST.get());
                            out.accept(SNAKE_CATALYST.get());
                        })
                        .build());

        public static void register(IEventBus bus) {
            ITEMS.register(bus);
            TABS.register(bus);
        }

        /** Al usarlo (clic derecho) invoca al Servant asociado si todavía no tienes uno. */
        public static class CatalystItem extends Item {
            private final Servant servant;

            public CatalystItem(Properties props, Servant servant) {
                super(props);
                this.servant = servant;
            }

            @Override
            public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                ItemStack stack = player.getItemInHand(hand);
                if (!level.isClientSide && player instanceof ServerPlayer sp) {
                    if (!FateData.servant(sp).equals("none")) {
                        sp.displayClientMessage(Component.translatable("msg.fatemod.already"), true);
                        return InteractionResultHolder.fail(stack);
                    }
                    FateData.setServant(sp, servant.id);
                    FateData.setMana(sp, FateData.MAX_MANA);
                    if (!sp.getAbilities().instabuild) stack.shrink(1);

                    LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
                    if (bolt != null) {
                        bolt.moveTo(sp.getX(), sp.getY(), sp.getZ());
                        bolt.setVisualOnly(true);
                        level.addFreshEntity(bolt);
                    }
                    level.playSound(null, sp.blockPosition(), SoundEvents.BEACON_POWER_SELECT, SoundSource.PLAYERS, 1f, 0.8f);
                    sp.sendSystemMessage(Component.translatable("msg.fatemod.summoned", Component.translatable("servant.fatemod." + servant.id)));
                    Network.sync(sp);
                }
                return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
            }
        }
    }

    // =====================================================================
    // EVENTOS Y COMANDOS
    // =====================================================================
    public static final class Events {
        private Events() {}

        public static void register() {
            IEventBus bus = NeoForge.EVENT_BUS;
            bus.addListener(Events::onPlayerTick);
            bus.addListener(Events::onServerTick);
            bus.addListener(Events::onClone);
            bus.addListener(Events::onLogin);
            bus.addListener(Events::onRespawn);
            bus.addListener(Events::onLogout);
            bus.addListener(Events::onCommands);
        }

        private static void onServerTick(ServerTickEvent.Post e) {
            Abilities.tickPending();
        }

        /** Regeneración de maná: 1 punto cada 10 ticks (2 por segundo). */
        private static void onPlayerTick(PlayerTickEvent.Post e) {
            if (!(e.getEntity() instanceof ServerPlayer p)) return;
            if (p.tickCount % 10 != 0) return;
            if (FateData.servant(p).equals("none")) return;
            if (FateData.mana(p) < FateData.MAX_MANA) {
                FateData.setMana(p, FateData.mana(p) + 1);
                Network.sync(p);
            }
        }

        private static void onClone(PlayerEvent.Clone e) {
            CompoundTag old = e.getOriginal().getPersistentData();
            if (old.contains(FateData.KEY)) {
                e.getEntity().getPersistentData().put(FateData.KEY, old.getCompound(FateData.KEY).copy());
            }
            if (e.isWasDeath()) {
                FateData.setMana(e.getEntity(), FateData.MAX_MANA);
            }
        }

        private static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
            if (e.getEntity() instanceof ServerPlayer p) Network.sync(p);
        }

        private static void onRespawn(PlayerEvent.PlayerRespawnEvent e) {
            if (e.getEntity() instanceof ServerPlayer p) Network.sync(p);
        }

        private static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
            Abilities.forget(e.getEntity().getUUID());
        }

        private static void onCommands(RegisterCommandsEvent e) {
            e.getDispatcher().register(Commands.literal("fate")
                    .requires(s -> s.hasPermission(2))
                    .then(Commands.literal("servant")
                            .then(Commands.argument("id", StringArgumentType.word())
                                    .suggests((c, b) -> SharedSuggestionProvider.suggest(new String[]{"artoria", "gilgamesh", "none"}, b))
                                    .executes(c -> {
                                        ServerPlayer p = c.getSource().getPlayerOrException();
                                        String id = StringArgumentType.getString(c, "id");
                                        if (!id.equals("none") && Servant.byId(id) == null) {
                                            c.getSource().sendFailure(Component.translatable("msg.fatemod.unknown"));
                                            return 0;
                                        }
                                        FateData.setServant(p, id);
                                        FateData.setMana(p, FateData.MAX_MANA);
                                        Network.sync(p);
                                        c.getSource().sendSuccess(() -> Component.translatable("msg.fatemod.set", id), true);
                                        return 1;
                                    })))
                    .then(Commands.literal("reset")
                            .executes(c -> {
                                ServerPlayer p = c.getSource().getPlayerOrException();
                                FateData.reset(p);
                                Abilities.forget(p.getUUID());
                                Network.sync(p);
                                c.getSource().sendSuccess(() -> Component.translatable("msg.fatemod.reset"), true);
                                return 1;
                            })));
        }
    }

    // =====================================================================
    // CLIENTE: TECLAS Y HUD
    // =====================================================================
    public static final class ClientSetup {
        private ClientSetup() {}

        private static final KeyMapping[] KEYS = new KeyMapping[4];

        public static void init(IEventBus modBus) {
            String[] names = {"skill1", "skill2", "noble_phantasm", "command_seal"};
            int[] codes = {GLFW.GLFW_KEY_Z, GLFW.GLFW_KEY_X, GLFW.GLFW_KEY_C, GLFW.GLFW_KEY_V};
            for (int i = 0; i < KEYS.length; i++) {
                KEYS[i] = new KeyMapping("key.fatemod." + names[i], codes[i], "key.categories.fatemod");
            }

            modBus.addListener((RegisterKeyMappingsEvent e) -> {
                for (KeyMapping k : KEYS) e.register(k);
            });

            modBus.addListener((RegisterGuiLayersEvent e) ->
                    e.registerAboveAll(FateMod.id("hud"), ClientSetup::renderHud));

            NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post e) -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc.player == null || mc.screen != null) return;
                for (int i = 0; i < KEYS.length; i++) {
                    while (KEYS[i].consumeClick()) {
                        PacketDistributor.sendToServer(new Network.AbilityPayload(i));
                    }
                }
            });
        }

        private static void renderHud(GuiGraphics g, DeltaTracker delta) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.options.hideGui || mc.player == null || ClientData.servant.equals("none")) return;

            int x = 10, y = 10;
            g.drawString(mc.font, Component.translatable("servant.fatemod." + ClientData.servant), x, y, 0xFFFFFF);
            g.fill(x, y + 12, x + 102, y + 20, 0xAA000000);
            int w = 100 * ClientData.mana / FateData.MAX_MANA;
            g.fill(x + 1, y + 13, x + 1 + w, y + 19, 0xFF3A8DFF);
            g.drawString(mc.font, Component.translatable("hud.fatemod.seals", ClientData.seals), x, y + 24, 0xFF4040);
        }
    }
}
