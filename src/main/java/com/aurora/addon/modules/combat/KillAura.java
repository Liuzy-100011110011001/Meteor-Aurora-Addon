package com.aurora.addon.modules.combat;

import com.aurora.addon.Aurora;
import com.aurora.addon.mixin.ClientPlayerEntityAccessor;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.Renderer3D;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.ColorSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.entity.player.SendMovementPacketsEvent;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.AttributeModifiersComponent;
import net.minecraft.component.type.WeaponComponent;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.EndermanEntity;
import net.minecraft.entity.mob.PiglinEntity;
import net.minecraft.entity.mob.SpiderEntity;
import net.minecraft.entity.mob.ZombifiedPiglinEntity;
import net.minecraft.entity.passive.IronGolemEntity;
import net.minecraft.entity.passive.PassiveEntity;
import net.minecraft.entity.passive.TameableEntity;
import net.minecraft.entity.TrackedPosition;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.MaceItem;
import net.minecraft.item.TridentItem;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInputC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.PlayerInput;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;


/**
 * Aurora 杀戮光环。
 *
 * <p>完整移植自 YachiyoC 的 {@code dev.yachiyoc.module.impl.combat.Aura}（含 TargetSelector、
 * GrimReach、AttackScheduler、GhostHand、ServerMovementState、EspRenderer/SonarRenderer 等全部行为）。
 */
public class KillAura extends Module {

    // ------------------------------------------------------------------
    // 枚举（对应 YachiyoC 的同名枚举）
    // ------------------------------------------------------------------

    public enum TargetPriority {
        NEAREST, CROSSHAIR;

        @Override
        public String toString() {
            return switch (this) {
                case NEAREST -> "最近";
                case CROSSHAIR -> "准星";
            };
        }
    }

    public enum RotationChoice {
        FOLLOW, NONE, DELAY_MOVEMENT, MOVEMENT_POST, LEGACY_SILENT, SILENT_MOVEMENT;

        @Override
        public String toString() {
            return switch (this) {
                case FOLLOW -> "跟随服务器";
                case NONE -> "无旋转";
                case DELAY_MOVEMENT -> "延迟移动";
                case MOVEMENT_POST -> "移动包之后";
                case LEGACY_SILENT -> "传统静默";
                case SILENT_MOVEMENT -> "静默移动";
            };
        }
    }

    public enum WeaponType {
        SWORD, AXE, SPEAR, MACE, TRIDENT, ANY;

        @Override
        public String toString() {
            return switch (this) {
                case SWORD -> "剑";
                case AXE -> "斧";
                case SPEAR -> "矛";
                case MACE -> "重锤";
                case TRIDENT -> "三叉戟";
                case ANY -> "任意武器";
            };
        }

        public boolean matches(ItemStack stack) {
            if (stack == null || stack.isEmpty()) return false;

            return switch (this) {
                case SWORD -> stack.isIn(ItemTags.SWORDS);
                case AXE -> stack.isIn(ItemTags.AXES);
                case SPEAR -> stack.isIn(ItemTags.SPEARS);
                case MACE -> stack.getItem() instanceof MaceItem;
                case TRIDENT -> stack.getItem() instanceof TridentItem;
                case ANY -> stack.get(DataComponentTypes.WEAPON) != null
                    || stack.get(DataComponentTypes.TOOL) != null
                    || stack.get(DataComponentTypes.BLOCKS_ATTACKS) != null
                    || stack.isIn(ItemTags.SWORDS)
                    || stack.isIn(ItemTags.AXES)
                    || stack.isIn(ItemTags.SPEARS);
            };
        }
    }

    public enum WeaponSwitchMode {
        SILENT, PER_ATTACK, SWAP_BACK;

        @Override
        public String toString() {
            return switch (this) {
                case SILENT -> "静默切换";
                case PER_ATTACK -> "每次攻击切换";
                case SWAP_BACK -> "切换后还原";
            };
        }
    }

    public enum EspMode {
        SONAR, HALO;

        @Override
        public String toString() {
            return switch (this) {
                case SONAR -> "声呐";
                case HALO -> "光环";
            };
        }
    }

    // ------------------------------------------------------------------
    // 设置
    // ------------------------------------------------------------------

    private final SettingGroup sgTargeting = settings.getDefaultGroup();
    private final SettingGroup sgAttack = settings.createGroup("攻击");
    private final SettingGroup sgWeapons = settings.createGroup("武器");
    private final SettingGroup sgMace = settings.createGroup("重锤");
    private final SettingGroup sgVisuals = settings.createGroup("视觉");
    private final SettingGroup sgMisc = settings.createGroup("杂项");

    // 目标

    private final Setting<Double> range = sgTargeting.add(new DoubleSetting.Builder()
        .name("距离")
        .description("锁定目标与出手的最大距离。")
        .defaultValue(3.0)
        .min(1.0)
        .sliderRange(1.0, 6.0)
        .build()
    );

    private final Setting<Set<EntityType<?>>> targets = sgTargeting.add(new EntityTypeListSetting.Builder()
        .name("目标")
        .description("要攻击的实体类型。")
        .defaultValue(
            EntityType.PLAYER,
            EntityType.ZOMBIE,
            EntityType.SKELETON,
            EntityType.CREEPER,
            EntityType.SPIDER,
            EntityType.ENDERMAN,
            EntityType.WITCH,
            EntityType.SLIME,
            EntityType.BLAZE,
            EntityType.PILLAGER,
            EntityType.VINDICATOR,
            EntityType.RAVAGER
        )
        .onlyAttackable()
        .build()
    );

    private final Setting<Boolean> throughWalls = sgTargeting.add(new BoolSetting.Builder()
        .name("穿墙")
        .description("可以攻击墙后的目标。")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> grimEyeHeight = sgTargeting.add(new BoolSetting.Builder()
        .name("Grim眼高")
        .description("使用 Grim 的三段眼高（1.62 / 1.27 / 0.4）计算距离与射线。")
        .defaultValue(true)
        .build()
    );

    private final Setting<TargetPriority> targetPriority = sgTargeting.add(new EnumSetting.Builder<TargetPriority>()
        .name("目标优先级")
        .description("目标选择方式。")
        .defaultValue(TargetPriority.CROSSHAIR)
        .build()
    );

    private final Setting<Double> reachMargin = sgTargeting.add(new DoubleSetting.Builder()
        .name("攻击距离余量")
        .description("攻击距离安全边距。")
        .defaultValue(0.15)
        .min(0.0)
        .sliderRange(0.0, 0.5)
        .build()
    );

    // 攻击

    private final Setting<RotationChoice> rotation = sgAttack.add(new EnumSetting.Builder<RotationChoice>()
        .name("旋转模式")
        .description("旋转模式。")
        .defaultValue(RotationChoice.FOLLOW)
        .build()
    );

    private final Setting<Integer> attackDelay = sgAttack.add(new IntSetting.Builder()
        .name("攻击间隔")
        .description("两次攻击之间的最小间隔（毫秒），0 表示使用武器冷却。")
        .defaultValue(0)
        .min(0)
        .sliderRange(0, 1000)
        .build()
    );

    private final Setting<Boolean> pauseEating = sgAttack.add(new BoolSetting.Builder()
        .name("进食暂停")
        .description("进食时暂停攻击。")
        .defaultValue(true)
        .build()
    );

    // 武器

    private final Setting<Boolean> autoSwap = sgWeapons.add(new BoolSetting.Builder()
        .name("自动切武器")
        .description("自动切换到合适的武器。")
        .defaultValue(true)
        .build()
    );

    private final Setting<WeaponType> weaponType = sgWeapons.add(new EnumSetting.Builder<WeaponType>()
        .name("武器类型")
        .description("自动切换时使用的武器类型。")
        .defaultValue(WeaponType.SWORD)
        .visible(() -> autoSwap.get())
        .build()
    );

    private final Setting<WeaponSwitchMode> switchMode = sgWeapons.add(new EnumSetting.Builder<WeaponSwitchMode>()
        .name("切换方式")
        .description("切换武器的方式。")
        .defaultValue(WeaponSwitchMode.SILENT)
        .visible(() -> autoSwap.get())
        .build()
    );

    private final Setting<Boolean> swapInventory = sgWeapons.add(new BoolSetting.Builder()
        .name("背包切换")
        .description("允许从背包中切换武器。")
        .defaultValue(true)
        .visible(() -> autoSwap.get())
        .build()
    );

    private final Setting<Boolean> weaponCooldown = sgWeapons.add(new BoolSetting.Builder()
        .name("武器冷却")
        .description("按目标武器的攻击速度计算冷却。")
        .defaultValue(true)
        .visible(() -> autoSwap.get() && attackDelay.get() <= 0)
        .build()
    );

    // 重锤

    private final Setting<Boolean> maceSwap = sgMace.add(new BoolSetting.Builder()
        .name("重锤切换")
        .description("满足条件时自动切换重锤。")
        .defaultValue(false)
        .visible(() -> autoSwap.get())
        .build()
    );

    private final Setting<Boolean> maceSpoof = sgMace.add(new BoolSetting.Builder()
        .name("重锤伪造下落")
        .description("伪造下落距离以触发重锤伤害。")
        .defaultValue(false)
        .visible(() -> autoSwap.get() && maceSwap.get())
        .build()
    );

    private final Setting<Boolean> maceSilent = sgMace.add(new BoolSetting.Builder()
        .name("重锤静默")
        .description("用静默切换的方式使用重锤。")
        .defaultValue(true)
        .visible(() -> autoSwap.get() && maceSwap.get())
        .build()
    );

    private final Setting<Double> maceFall = sgMace.add(new DoubleSetting.Builder()
        .name("重锤下落距离")
        .description("触发重锤所需的下落距离。")
        .defaultValue(1.5)
        .min(0.0)
        .sliderRange(0.0, 30.0)
        .visible(() -> autoSwap.get() && maceSwap.get() && !maceSpoof.get())
        .build()
    );

    private final Setting<Integer> maceSpoofHeight = sgMace.add(new IntSetting.Builder()
        .name("伪造下落高度")
        .description("伪造的下落高度。")
        .defaultValue(25)
        .min(3)
        .sliderRange(3, 100)
        .visible(() -> autoSwap.get() && maceSwap.get() && maceSpoof.get())
        .build()
    );

    // 视觉

    private final Setting<Boolean> espEnabled = sgVisuals.add(new BoolSetting.Builder()
        .name("ESP")
        .description("渲染目标 ESP。")
        .defaultValue(true)
        .build()
    );

    private final Setting<EspMode> espStyle = sgVisuals.add(new EnumSetting.Builder<EspMode>()
        .name("ESP样式")
        .description("ESP 样式。")
        .defaultValue(EspMode.HALO)
        .visible(() -> espEnabled.get())
        .build()
    );

    private final Setting<Boolean> espThroughWalls = sgVisuals.add(new BoolSetting.Builder()
        .name("ESP穿墙")
        .description("ESP 穿墙渲染。")
        .defaultValue(true)
        .visible(() -> espEnabled.get())
        .build()
    );

    private final Setting<Double> espThickness = sgVisuals.add(new DoubleSetting.Builder()
        .name("线条粗细")
        .description("ESP 线条粗细。")
        .defaultValue(2.5)
        .min(0.5)
        .sliderRange(0.5, 6.0)
        .visible(() -> espEnabled.get())
        .build()
    );

    private final Setting<SettingColor> espSonarColor = sgVisuals.add(new ColorSetting.Builder()
        .name("声呐颜色")
        .description("声呐颜色。")
        .defaultValue(new SettingColor(-855692758))
        .visible(() -> espEnabled.get() && espStyle.get() == EspMode.SONAR)
        .build()
    );

    private final Setting<Double> espSonarRadius = sgVisuals.add(new DoubleSetting.Builder()
        .name("声呐半径")
        .description("声呐最大半径。")
        .defaultValue(2.0)
        .min(0.5)
        .sliderRange(0.5, 4.0)
        .visible(() -> espEnabled.get() && espStyle.get() == EspMode.SONAR)
        .build()
    );

    private final Setting<Double> espSonarPeriod = sgVisuals.add(new DoubleSetting.Builder()
        .name("声呐周期")
        .description("声呐脉冲周期（秒）。")
        .defaultValue(1.6)
        .min(0.8)
        .sliderRange(0.8, 3.0)
        .visible(() -> espEnabled.get() && espStyle.get() == EspMode.SONAR)
        .build()
    );

    private final Setting<Double> espSonarSpacing = sgVisuals.add(new DoubleSetting.Builder()
        .name("声呐间距")
        .description("声呐环间距。")
        .defaultValue(0.3)
        .min(0.1)
        .sliderRange(0.1, 1.0)
        .visible(() -> espEnabled.get() && espStyle.get() == EspMode.SONAR)
        .build()
    );

    private final Setting<Integer> espSonarSpokes = sgVisuals.add(new IntSetting.Builder()
        .name("声呐细分")
        .description("声呐细分。")
        .defaultValue(12)
        .min(3)
        .sliderRange(3, 24)
        .visible(() -> espEnabled.get() && espStyle.get() == EspMode.SONAR)
        .build()
    );

    private final Setting<SettingColor> espHaloColor = sgVisuals.add(new ColorSetting.Builder()
        .name("光环颜色")
        .description("光环颜色。")
        .defaultValue(new SettingColor(-641097473))
        .visible(() -> espEnabled.get() && espStyle.get() == EspMode.HALO)
        .build()
    );

    private final Setting<Double> espHaloAmplitude = sgVisuals.add(new DoubleSetting.Builder()
        .name("光环幅度")
        .description("光环上下摆动幅度。")
        .defaultValue(0.6)
        .min(0.0)
        .sliderRange(0.0, 1.0)
        .visible(() -> espEnabled.get() && espStyle.get() == EspMode.HALO)
        .build()
    );

    private final Setting<Integer> espHaloTrail = sgVisuals.add(new IntSetting.Builder()
        .name("光环拖尾")
        .description("光环拖尾长度。")
        .defaultValue(5)
        .min(0)
        .sliderRange(0, 8)
        .visible(() -> espEnabled.get() && espStyle.get() == EspMode.HALO)
        .build()
    );

    // ---------- 杂项 ----------

    private final Setting<Boolean> ignoreNamed = sgMisc.add(new BoolSetting.Builder()
        .name("忽略命名")
        .description("不攻击带有自定义名称的实体。")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> ignoreNeutral = sgMisc.add(new BoolSetting.Builder()
        .name("忽略中立")
        .description("不攻击中立生物（动物、村民、末影人、僵尸猪灵、蜘蛛、猪灵、铁傀儡等）；被激怒的中立生物照打。")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> ignoreTamed = sgMisc.add(new BoolSetting.Builder()
        .name("忽略驯服")
        .description("不攻击已被驯服的生物（狼、猫等）。")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> pauseBaritone = sgMisc.add(new BoolSetting.Builder()
        .name("暂停Baritone")
        .description("有攻击目标时暂停 Baritone 寻路，脱离战斗后恢复。")
        .defaultValue(true)
        .build()
    );

    // ------------------------------------------------------------------
    // 运行时状态
    // ------------------------------------------------------------------

    private Entity espTarget;

    private final GhostHand ghostHand = new GhostHand();
    private final ServerMovementState movementState = new ServerMovementState();
    private final EspRenderer espRenderer = new EspRenderer();
    private final RotationManager rotationManager = new RotationManager();

    /** Baritone 是否由本模块暂停中。 */
    private boolean baritonePaused = false;

    public KillAura() {
        super(Aurora.CATEGORYCOMBAT, "Aurora杀戮光环", "Aurora杀戮光环");
    }

    @Override
    public void onDeactivate() {
        rotationManager.clearAim();
        espTarget = null;
        espRenderer.clear();
        if (MeteorClient.mc.player != null) ghostHand.release(MeteorClient.mc.player);
        resumeBaritone();
    }

    // ------------------------------------------------------------------
    // 事件
    // ------------------------------------------------------------------

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        rotationManager.flushPostAttack();

        ClientPlayerEntity player = MeteorClient.mc.player;
        if (player == null || MeteorClient.mc.world == null || MeteorClient.mc.interactionManager == null) return;
        if (!MeteorClient.mc.world.getTickManager().shouldTick()) return;

        aimAndAttack(MeteorClient.mc, player);
    }

    @EventHandler
    private void onTickEnd(TickEvent.Post event) {
        rotationManager.endTick();
        ghostHand.onTickEnd();
        movementState.onTickEnd();
    }

    @EventHandler
    private void onSendPacket(PacketEvent.Send event) {
        if (event.packet instanceof PlayerMoveC2SPacket packet) movementState.onMovePacket(packet);
    }

    @EventHandler
    private void onSendMovementPacketsPre(SendMovementPacketsEvent.Pre event) {
        rotationManager.beforeMovementPacket(MeteorClient.mc.player);
    }

    @EventHandler
    private void onSendMovementPacketsPost(SendMovementPacketsEvent.Post event) {
        rotationManager.afterMovementPacket(MeteorClient.mc.player);
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        Entity target = espTarget;

        if (target == null || target.isRemoved() || !espEnabled.get()) {
            espRenderer.fadeOut(event);
            return;
        }

        Vec3d lerped = target.getLerpedPos(event.tickDelta);
        Box box = target.getBoundingBox().offset(lerped.subtract(target.getEntityPos()));

        EspStyle style = new EspStyle(
            new Color(espSonarColor.get().getPacked()),
            new Color(espHaloColor.get().getPacked()),
            espThickness.get().floatValue(),
            espSonarRadius.get().floatValue(),
            espSonarPeriod.get().floatValue(),
            espSonarSpacing.get().floatValue(),
            espSonarSpokes.get(),
            espHaloAmplitude.get().floatValue(),
            espHaloTrail.get()
        );

        espRenderer.render(event, box, style, espStyle.get(), target.getId(), espThroughWalls.get());
    }

    // ------------------------------------------------------------------
    // 主循环（对应 Aura#aimAndAttack）
    // ------------------------------------------------------------------

    private void aimAndAttack(MinecraftClient client, ClientPlayerEntity player) {
        boolean swap = autoSwap.get();
        WeaponSwitchMode mode = switchMode.get();

        if (pauseEating.get() && isConsuming(player)) {
            rotationManager.clearAim();
            espTarget = null;
            handleBaritonePause(false);
            return;
        }

        Entity target = TargetSelector.findBest(client, player, new Filter(
            range.get(),
            Set.copyOf(targets.get()),
            throughWalls.get(),
            false,
            grimEyeHeight.get(),
            targetPriority.get(),
            ignoreNamed.get(),
            ignoreNeutral.get(),
            ignoreTamed.get()
        ));

        if (target == null) {
            rotationManager.clearAim();
            espTarget = null;
            if (swap) ghostHand.release(player);
            handleBaritonePause(false);
            return;
        }

        handleBaritonePause(true);
        espTarget = target;

        WeaponType category = maceMode(player) ? WeaponType.MACE : weaponType.get();
        boolean silentMace = category == WeaponType.MACE && maceSilent.get();

        if (swap && mode == WeaponSwitchMode.SWAP_BACK && !silentMace) {
            ghostHand.hold(player, category, swapInventory.get(), true);
        }

        boolean deferred = resolveRotation(rotation.get()) == RotationModeKind.SILENT_MOVEMENT
            || resolveRotation(rotation.get()) == RotationModeKind.DELAY_MOVEMENT;

        Vec3d feet = deferred ? player.getEntityPos().add(player.getVelocity()) : player.getEntityPos();
        Box targetBox = target.getBoundingBox();
        if (deferred) targetBox = targetBox.offset(target.getVelocity());

        Box boxNow = serverAwareBox(targetBox, target);
        Box boxNext = boxNow.offset(target.getVelocity());

        double[] eyes = grimEyeHeight.get() ? GrimReach.GRIM_EYES : new double[]{player.getEyeHeight(player.getPose())};

        Aim aim = worse(GrimReach.bestAim(feet, boxNow, range.get(), eyes), GrimReach.bestAim(feet, boxNext, range.get(), eyes));
        if (aim == null) return;

        float[] angles = anglesTo(player, aim.dir().x, aim.dir().y, aim.dir().z);
        int delay = attackDelay.get();

        if (!cooldownReady(player, delay)) return;
        if (aim.distance() > range.get() - reachMargin.get()) return;

        WeaponType finalCategory = category;
        Entity finalTarget = target;
        float yaw = angles[0];
        float pitch = angles[1];

        rotationManager.run(resolveRotation(rotation.get()), yaw, pitch, () -> {
            try {
                // Aura 在真正下手前先按攻击角度写一包服务器视角
                rotationManager.snapAim(player, yaw, pitch);

                if (swap) {
                    if (silentMace) {
                        attackSilent(client, player, finalTarget, finalCategory);
                        return;
                    }

                    switch (mode) {
                        case SILENT -> attackSilent(client, player, finalTarget, finalCategory);
                        case PER_ATTACK -> {
                            ghostHand.hold(player, finalCategory, swapInventory.get(), false);
                            applyMaceSpoof(player, finalCategory);
                            AttackScheduler.attackNow(client, player, finalTarget);
                        }
                        case SWAP_BACK -> {
                            applyMaceSpoof(player, finalCategory);
                            AttackScheduler.attackNow(client, player, finalTarget);
                        }
                    }
                } else {
                    AttackScheduler.attack(client, player, finalTarget, delay);
                }
            } finally {
                rotationManager.snapAfterAttack(player, yaw, pitch);
            }
        });
    }

    // ------------------------------------------------------------------
    // Baritone 暂停控制
    // ------------------------------------------------------------------

    private void handleBaritonePause(boolean shouldPause) {
        if (!pauseBaritone.get()) {
            if (baritonePaused) resumeBaritone();
            return;
        }

        if (shouldPause && !baritonePaused) {
            pauseBaritone();
        } else if (!shouldPause && baritonePaused) {
            resumeBaritone();
        }
    }

    private void pauseBaritone() {
        if (baritonePaused) return;

        try {
            Class<?> apiClass = Class.forName("baritone.api.BaritoneAPI");
            Object provider = apiClass.getMethod("getProvider").invoke(null);
            Object primary = provider.getClass().getMethod("getPrimaryBaritone").invoke(provider);
            Object commandManager = primary.getClass().getMethod("getCommandManager").invoke(primary);
            commandManager.getClass().getMethod("execute", String.class).invoke(commandManager, "pause");
            baritonePaused = true;
        } catch (Exception ignored) {
        }
    }

    private void resumeBaritone() {
        if (!baritonePaused) return;

        try {
            Class<?> apiClass = Class.forName("baritone.api.BaritoneAPI");
            Object provider = apiClass.getMethod("getProvider").invoke(null);
            Object primary = provider.getClass().getMethod("getPrimaryBaritone").invoke(provider);
            Object commandManager = primary.getClass().getMethod("getCommandManager").invoke(primary);
            commandManager.getClass().getMethod("execute", String.class).invoke(commandManager, "resume");
        } catch (Exception ignored) {
        } finally {
            baritonePaused = false;
        }
    }

    private boolean cooldownReady(ClientPlayerEntity player, int delay) {
        boolean weaponMode = weaponCooldown.get() && autoSwap.get() && delay <= 0;
        ItemStack weapon = weaponMode
            ? ghostHand.findWeaponStack(player, weaponType.get(), swapInventory.get())
            : ItemStack.EMPTY;

        return weaponMode
            ? AttackScheduler.canAttack(player, delay, weapon)
            : AttackScheduler.canAttack(player, delay);
    }

    private boolean maceMode(ClientPlayerEntity player) {
        if (!maceSwap.get()) return false;
        if (player.isGliding()) return false;
        if (!maceSpoof.get() && movementState.fallDistance() < maceFall.get()) return false;

        return !ghostHand.findWeaponStack(player, WeaponType.MACE, swapInventory.get()).isEmpty();
    }

    private void applyMaceSpoof(ClientPlayerEntity player, WeaponType category) {
        if (category == WeaponType.MACE && maceSpoof.get()) {
            movementState.spoofFall(player, maceSpoofHeight.get());
        }
    }

    private void attackSilent(MinecraftClient client, ClientPlayerEntity player, Entity target, WeaponType category) {
        int hotbar = ghostHand.findHotbarSlot(player, category);

        if (hotbar >= 0) {
            applyMaceSpoof(player, category);
            AttackScheduler.attackSilent(client, player, target, hotbar);
            return;
        }

        Runnable restore = swapInventory.get() && !ghostHand.silentBusy(player)
            ? ghostHand.swapInSilent(player, category)
            : null;

        if (restore == null) {
            applyMaceSpoof(player, category);
            AttackScheduler.attackNow(client, player, target);
            return;
        }

        try {
            applyMaceSpoof(player, category);
            AttackScheduler.attackNow(client, player, target);
        } finally {
            restore.run();
        }
    }

    private static boolean isConsuming(ClientPlayerEntity player) {
        return player.isUsingItem() && player.getActiveItem().contains(DataComponentTypes.FOOD);
    }

    /**
     * 对应 Aura#serverAwareBox：把客户端看到的包围盒向服务器位置靠拢。
     */
    private static Box serverAwareBox(Box box, Entity target) {
        TrackedPosition tracked = target.getTrackedPosition();
        if (tracked == null) return box;

        Vec3d trackedPos = tracked.getPos();
        if (trackedPos == null) return box;

        Vec3d delta = trackedPos.subtract(target.getEntityPos());
        double lengthSq = delta.lengthSquared();
        if (lengthSq < 1.0E-6 || lengthSq > 4.0) return box;

        return box.union(box.offset(delta));
    }

    private static Aim worse(Aim a, Aim b) {
        if (a == null) return b;
        if (b == null) return a;
        return b.distance() > a.distance() ? b : a;
    }

    // ------------------------------------------------------------------
    // 旋转（对应 RotationManager）
    // ------------------------------------------------------------------

    private enum RotationModeKind {
        NONE, SILENT_MOVEMENT, DELAY_MOVEMENT, MOVEMENT_POST, LEGACY_SILENT
    }

    private static RotationModeKind resolveRotation(RotationChoice choice) {
        return switch (choice) {
            case FOLLOW -> RotationModeKind.SILENT_MOVEMENT;
            case NONE -> RotationModeKind.NONE;
            case DELAY_MOVEMENT -> RotationModeKind.DELAY_MOVEMENT;
            case MOVEMENT_POST -> RotationModeKind.MOVEMENT_POST;
            case LEGACY_SILENT -> RotationModeKind.LEGACY_SILENT;
            case SILENT_MOVEMENT -> RotationModeKind.SILENT_MOVEMENT;
        };
    }

    /**
     * 对应 YachiyoC 的 rotation/RotationManager。
     *
     * <p>SILENT_MOVEMENT / DELAY_MOVEMENT 不会在本 tick 立即攻击：先把客户端朝向改掉，
     * 让本 tick 的移动包带上攻击角度，等移动包真正发完（SendMovementPacketsEvent.Post）
     * 再恢复客户端视角，把攻击推迟到下一 tick 的 START_CLIENT_TICK 执行，
     * 攻击前还会补一包带位置的 Full 包（snapAim）。
     */
    private final class RotationManager {
        private static final double POSITION_TRUST_SQ = 9.0;

        private boolean pending;
        private RotationModeKind pendingMode;
        private float oldYaw;
        private float oldPitch;
        private float targetYaw;
        private float targetPitch;
        private Runnable pendingAction;
        private boolean applied;

        private boolean hachimiActive;
        private float hachimiYaw;
        private float hachimiPitch;
        private float hachimiOldYaw;
        private float hachimiOldPitch;
        private float hachimiOldHeadYaw;
        private float hachimiOldBodyYaw;
        private Runnable hachimiAction;

        private Runnable postAttack;
        private float postAttackYaw;
        private float postAttackPitch;

        void run(RotationModeKind mode, float yaw, float pitch, Runnable action) {
            ClientPlayerEntity player = MeteorClient.mc.player;
            if (player == null || mode == null) return;

            if (mode == RotationModeKind.NONE) {
                action.run();
                return;
            }

            if (mode == RotationModeKind.MOVEMENT_POST) mode = RotationModeKind.DELAY_MOVEMENT;

            if (mode == RotationModeKind.LEGACY_SILENT) {
                snapAim(player, yaw, pitch);
                action.run();
            } else if (mode == RotationModeKind.SILENT_MOVEMENT) {
                if (!hachimiActive) {
                    hachimiOldYaw = player.getYaw();
                    hachimiOldPitch = player.getPitch();
                    hachimiOldHeadYaw = player.getHeadYaw();
                    hachimiOldBodyYaw = player.getBodyYaw();
                }

                hachimiActive = true;
                hachimiYaw = yaw;
                hachimiPitch = pitch;
                hachimiAction = action;
                player.setYaw(yaw);
                player.setPitch(pitch);
                player.setHeadYaw(yaw);
                player.setBodyYaw(yaw);
            } else {
                boolean carryOver = pending && !applied;
                pending = true;
                applied = false;
                pendingMode = mode;

                if (!carryOver) {
                    oldYaw = player.getYaw();
                    oldPitch = player.getPitch();
                }

                targetYaw = yaw;
                targetPitch = MathHelper.clamp(pitch, -90.0f, 90.0f);
                pendingAction = action;

                if (mode == RotationModeKind.DELAY_MOVEMENT) {
                    player.setYaw(targetYaw);
                    player.setPitch(targetPitch);
                }
            }
        }

        boolean snapAim(ClientPlayerEntity player, float yaw, float pitch) {
            if (player == null || player.networkHandler == null) return false;

            // 骑乘时客户端不能发自己的位置包，只能发视角包。
            if (player.hasVehicle()) return sendLook(player, yaw, pitch);

            movementState.ensure(player);

            float safePitch = MathHelper.clamp(pitch, -90.0f, 90.0f);
            float safeYaw = movementState.yaw() + MathHelper.wrapDegrees(yaw - movementState.yaw());
            if (!movementState.rotationDiffers(safeYaw, safePitch)) return false;

            double px = movementState.x();
            double py = movementState.y();
            double pz = movementState.z();

            double dx = player.getX() - px;
            double dy = player.getY() - py;
            double dz = player.getZ() - pz;

            if (dx * dx + dy * dy + dz * dz > POSITION_TRUST_SQ) {
                px = player.getX();
                py = player.getY();
                pz = player.getZ();
            }

            player.networkHandler.sendPacket(new PlayerMoveC2SPacket.Full(
                px, py, pz, safeYaw, safePitch, movementState.onGround(), player.horizontalCollision
            ));

            return true;
        }

        void snapAfterAttack(ClientPlayerEntity player, float yaw, float pitch) {
            if (player == null || player.networkHandler == null) return;

            movementState.ensure(player);

            float safePitch = MathHelper.clamp(pitch, -90.0f, 90.0f);
            float safeYaw = movementState.yaw() + MathHelper.wrapDegrees(yaw - movementState.yaw());

            player.networkHandler.sendPacket(new PlayerMoveC2SPacket.Full(
                movementState.x(), movementState.y(), movementState.z(),
                safeYaw, safePitch, movementState.onGround(), player.horizontalCollision
            ));
        }

        void beforeMovementPacket(ClientPlayerEntity player) {
            syncClientRotation(player);
            if (!applied && pending) applied = true;
        }

        /**
         * 对应 Aura 的 syncClientRotation：把「上次发给服务器的角度」写成服务器角度，
         * 避免本 tick 借道移动包时把攻击角当成已发送角度。
         */
        private void syncClientRotation(ClientPlayerEntity player) {
            if (player == null || player.networkHandler == null) return;

            movementState.ensure(player);

            if (player instanceof ClientPlayerEntityAccessor accessor) {
                accessor.setLastYawClient(movementState.yaw());
                accessor.setLastPitchClient(movementState.pitch());
            }
        }

        void afterMovementPacket(ClientPlayerEntity player) {
            if (!applied) return;

            if (pendingMode == RotationModeKind.DELAY_MOVEMENT && pendingAction != null) {
                postAttack = pendingAction;
                postAttackYaw = targetYaw;
                postAttackPitch = targetPitch;

                if (player != null) {
                    player.setYaw(oldYaw);
                    player.setPitch(oldPitch);
                }
            }

            pending = false;
            applied = false;
            pendingAction = null;
        }

        void clearAim() {
            ClientPlayerEntity player = MeteorClient.mc.player;

            if (pending && !applied && pendingMode == RotationModeKind.DELAY_MOVEMENT && player != null) {
                player.setYaw(oldYaw);
                player.setPitch(oldPitch);
            }

            pending = false;
            applied = false;
            pendingAction = null;

            if (hachimiActive && player != null) {
                player.setYaw(hachimiOldYaw);
                player.setPitch(hachimiOldPitch);
                player.setHeadYaw(hachimiOldHeadYaw);
                player.setBodyYaw(hachimiOldBodyYaw);
            }

            hachimiActive = false;
            hachimiAction = null;
        }

        void endTick() {
            ClientPlayerEntity player = MeteorClient.mc.player;

            if (hachimiActive) {
                postAttack = hachimiAction;
                postAttackYaw = hachimiYaw;
                postAttackPitch = hachimiPitch;

                if (player != null) {
                    player.setYaw(hachimiOldYaw);
                    player.setPitch(hachimiOldPitch);
                    player.setHeadYaw(hachimiOldHeadYaw);
                    player.setBodyYaw(hachimiOldBodyYaw);
                }

                hachimiActive = false;
                hachimiAction = null;
            }

            if (pending && !applied) {
                Runnable action = pendingAction;
                RotationModeKind mode = pendingMode;

                if (player != null && mode == RotationModeKind.DELAY_MOVEMENT) {
                    player.setYaw(oldYaw);
                    player.setPitch(oldPitch);
                }

                pending = false;
                applied = false;
                pendingAction = null;

                if (action != null) action.run();
            }
        }

        void flushPostAttack() {
            Runnable action = postAttack;
            if (action == null) return;

            postAttack = null;

            ClientPlayerEntity player = MeteorClient.mc.player;
            if (player == null) return;

            float yaw = player.getYaw();
            float pitch = player.getPitch();

            try {
                player.setYaw(postAttackYaw);
                player.setPitch(postAttackPitch);
                action.run();
            } finally {
                player.setYaw(yaw);
                player.setPitch(pitch);
            }
        }

        private boolean sendLook(ClientPlayerEntity player, float yaw, float pitch) {
            if (player == null || player.networkHandler == null) return false;

            movementState.ensure(player);

            float base = movementState.yaw();
            float safeYaw = base + MathHelper.wrapDegrees(yaw - base);
            float safePitch = MathHelper.clamp(pitch, -90.0f, 90.0f);
            if (!movementState.rotationDiffers(safeYaw, safePitch)) return false;

            player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                safeYaw, safePitch, movementState.onGround(), player.horizontalCollision
            ));

            return true;
        }
    }

    private static float[] anglesTo(PlayerEntity player, double dx, double dy, double dz) {
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float canonical = MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontal));

        float base = player == null ? canonical : player.getYaw();
        float yaw = base + MathHelper.wrapDegrees(canonical - base);

        return new float[]{yaw, MathHelper.clamp(pitch, -90.0f, 90.0f)};
    }

    // ------------------------------------------------------------------
    // 数据结构
    // ------------------------------------------------------------------

    private record Aim(Vec3d dir, double eyeHeight, double distance) {
    }

    private record Filter(
        double range,
        Set<EntityType<?>> entityTypes,
        boolean throughWalls,
        boolean livingOnly,
        boolean grimEyeHeight,
        TargetPriority priority,
        boolean ignoreNamed,
        boolean ignoreNeutral,
        boolean ignoreTamed
    ) {
    }

    private record EspStyle(
        Color sonarColor,
        Color haloColor,
        float thickness,
        float sonarRadius,
        float sonarPeriod,
        float sonarSpacing,
        int sonarSpokes,
        float haloAmplitude,
        int haloTail
    ) {
    }

    // ------------------------------------------------------------------
    // 距离工具（Box#squaredMagnitude 的等价实现，避免映射差异）
    // ------------------------------------------------------------------

    private static double boxPointDistanceSq(Box box, Vec3d point) {
        double dx = Math.max(Math.max(box.minX - point.x, 0.0), point.x - box.maxX);
        double dy = Math.max(Math.max(box.minY - point.y, 0.0), point.y - box.maxY);
        double dz = Math.max(Math.max(box.minZ - point.z, 0.0), point.z - box.maxZ);
        return dx * dx + dy * dy + dz * dz;
    }

    private static double boxBoxDistanceSq(Box a, Box b) {
        double dx = Math.max(Math.max(a.minX - b.maxX, b.minX - a.maxX), 0.0);
        double dy = Math.max(Math.max(a.minY - b.maxY, b.minY - a.maxY), 0.0);
        double dz = Math.max(Math.max(a.minZ - b.maxZ, b.minZ - a.maxZ), 0.0);
        return dx * dx + dy * dy + dz * dz;
    }

    // ------------------------------------------------------------------
    // GrimReach（完全移植）
    // ------------------------------------------------------------------

    private static final class GrimReach {
        static final double THRESHOLD = 5.0E-4;
        static final double MOVEMENT_THRESHOLD = 2.0E-4;
        static final double BOX_EXPAND = 7.0E-4;
        static final double RAY_LENGTH = 6.0;
        static final double MARGIN = 0.01;
        static final double[] GRIM_EYES = {1.62, 1.27, 0.4};
        private static final double EPS = 1.0E-8;

        static Vec3d look(float yaw, float pitch) {
            double yawRadians = Math.toRadians(-yaw);
            double pitchRadians = Math.toRadians(pitch);
            double pitchCos = Math.cos(pitchRadians);

            return new Vec3d(Math.sin(yawRadians) * pitchCos, -Math.sin(pitchRadians), Math.cos(yawRadians) * pitchCos);
        }

        static double entry(Vec3d eye, Vec3d dir, Box box, double maxLength) {
            double tMin = 0.0;
            double tMax = maxLength;

            double[] origin = {eye.x, eye.y, eye.z};
            double[] delta = {dir.x, dir.y, dir.z};
            double[] low = {box.minX, box.minY, box.minZ};
            double[] high = {box.maxX, box.maxY, box.maxZ};

            for (int axis = 0; axis < 3; axis++) {
                if (Math.abs(delta[axis]) < 1.0E-12) {
                    if (origin[axis] < low[axis] || origin[axis] > high[axis]) return Double.NaN;
                } else {
                    double t1 = (low[axis] - origin[axis]) / delta[axis];
                    double t2 = (high[axis] - origin[axis]) / delta[axis];
                    if (t1 > t2) {
                        double swap = t1;
                        t1 = t2;
                        t2 = swap;
                    }

                    if (t1 > tMin) tMin = t1;
                    if (t2 < tMax) tMax = t2;
                    if (tMin > tMax) return Double.NaN;
                }
            }

            return tMin;
        }

        static Vec3d closestPoint(Vec3d eye, Box box) {
            return new Vec3d(
                MathHelper.clamp(eye.x, box.minX, box.maxX),
                MathHelper.clamp(eye.y, box.minY, box.maxY),
                MathHelper.clamp(eye.z, box.minZ, box.maxZ)
            );
        }

        static Vec3d directionFor(Vec3d eye, Box box, double maxLength) {
            Vec3d toCenter = box.getCenter().subtract(eye);
            if (toCenter.lengthSquared() > EPS) {
                Vec3d dir = toCenter.normalize();
                if (!Double.isNaN(entry(eye, dir, box, maxLength))) return dir;
            }

            Vec3d toClosest = closestPoint(eye, box).subtract(eye);
            if (toClosest.lengthSquared() > EPS) return toClosest.normalize();

            return toCenter.lengthSquared() > EPS ? toCenter.normalize() : new Vec3d(0.0, 0.0, 1.0);
        }

        static Aim bestAim(Vec3d feet, Box box, double range, double[] eyeHeights) {
            Box expanded = box.expand(BOX_EXPAND);
            double[] eyes = eyeHeights != null && eyeHeights.length != 0 ? eyeHeights : GRIM_EYES;

            Aim best = null;

            for (double eyeHeight : eyes) {
                Vec3d eye = new Vec3d(feet.x, feet.y + eyeHeight, feet.z);
                Vec3d dir = directionFor(eye, expanded, range);
                double distance = entry(eye, dir, expanded, RAY_LENGTH);

                if (!Double.isNaN(distance)) {
                    distance = Math.max(0.0, distance);
                    if (best == null || distance < best.distance()) best = new Aim(dir, eyeHeight, distance);
                }
            }

            return best;
        }

        static Box withHistory(Box box, Vec3d perTickDelta) {
            if (perTickDelta == null) return box;

            double dx = perTickDelta.x;
            double dy = perTickDelta.y;
            double dz = perTickDelta.z;
            double lengthSq = dx * dx + dy * dy + dz * dz;

            return lengthSq > 4.0 || lengthSq < 1.0E-8 ? box : box.union(box.offset(-dx, -dy, -dz));
        }

        static double minDistance(Vec3d feet, Vec3d dir, Box box, double[] eyeHeights) {
            Box expanded = box.expand(BOX_EXPAND);
            double[] eyes = eyeHeights != null && eyeHeights.length != 0 ? eyeHeights : GRIM_EYES;
            double best = Double.MAX_VALUE;

            for (double eyeHeight : eyes) {
                double t = entry(new Vec3d(feet.x, feet.y + eyeHeight, feet.z), dir, expanded, RAY_LENGTH);
                if (!Double.isNaN(t)) {
                    if (t <= 0.0) return 0.0;
                    if (t < best) best = t;
                }
            }

            return best;
        }
    }

    // ------------------------------------------------------------------
    // TargetSelector（完全移植）
    // ------------------------------------------------------------------

    private static final class TargetSelector {
        private static final double[] STANDING_EYES = {1.62, 1.27, 0.4};
        private static final double[] GLIDING_EYES = {0.4, 1.62, 1.27};

        static Entity findBest(MinecraftClient client, ClientPlayerEntity player, Filter filter) {
            if (client.world == null || filter.entityTypes().isEmpty()) return null;

            List<Entity> candidates = new ArrayList<>();

            for (Entity entity : client.world.getEntities()) {
                if (valid(player, entity, filter)) candidates.add(entity);
            }

            if (candidates.isEmpty()) return null;

            if (filter.priority() != TargetPriority.CROSSHAIR) {
                Entity best = null;
                double bestDistance = Double.MAX_VALUE;

                for (Entity entity : candidates) {
                    double distance = nearest(player, entity.getBoundingBox(), filter.grimEyeHeight());
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = entity;
                    }
                }

                return best;
            }

            Vec3d eye = player.getEyePos();
            Vec3d look = player.getRotationVec(1.0f);
            Entity best = null;
            double bestAngle = Double.MAX_VALUE;
            double bestDistance = Double.MAX_VALUE;

            for (Entity entity : candidates) {
                double angle = crosshairAngle(eye, look, entity.getBoundingBox());
                double distance = nearest(player, entity.getBoundingBox(), filter.grimEyeHeight());

                if (best == null || angle < bestAngle - 0.5 || angle <= bestAngle + 0.5 && distance < bestDistance) {
                    bestAngle = angle;
                    bestDistance = distance;
                    best = entity;
                }
            }

            return best;
        }

        private static double crosshairAngle(Vec3d eye, Vec3d look, Box box) {
            if (look == null || look.lengthSquared() < 1.0E-6) return 0.0;

            Vec3d dir = look.normalize();
            if (!Double.isNaN(GrimReach.entry(eye, dir, box, 8.0))) return 0.0;

            double best = Double.MAX_VALUE;

            for (int i = 0; i < 10; i++) {
                Vec3d point;
                if (i < 8) {
                    point = new Vec3d(
                        (i & 1) != 0 ? box.maxX : box.minX,
                        (i & 2) != 0 ? box.maxY : box.minY,
                        (i & 4) != 0 ? box.maxZ : box.minZ
                    );
                } else if (i == 8) {
                    point = box.getCenter();
                } else {
                    point = GrimReach.closestPoint(eye, box);
                }

                Vec3d to = point.subtract(eye);
                if (to.lengthSquared() < 1.0E-6) return 0.0;

                double cos = dir.dotProduct(to.normalize());
                double angle = Math.toDegrees(Math.acos(MathHelper.clamp(cos, -1.0, 1.0)));
                if (angle < best) best = angle;
            }

            return best;
        }

        static double nearest(ClientPlayerEntity player, Box box, boolean expandEyes) {
            Vec3d feet = player.getEntityPos();
            double best = Double.MAX_VALUE;

            for (double height : eyeHeights(player, expandEyes)) {
                double distance = Math.sqrt(boxPointDistanceSq(box, feet.add(0.0, height, 0.0)));
                if (distance < best) best = distance;
            }

            return best;
        }

        private static double[] eyeHeights(ClientPlayerEntity player, boolean expand) {
            if (!expand) {
                return new double[]{player.getEyeHeight(player.getPose())};
            }

            double[] base = !player.isGliding() && !player.isSwimming() && !player.isUsingRiptide()
            ? STANDING_EYES : GLIDING_EYES;
            double scale = player.getScale();

            double[] heights = new double[base.length + 2];
            for (int i = 0; i < base.length; i++) heights[i] = base[i] * scale;

            heights[base.length] = player.getStandingEyeHeight();
            heights[base.length + 1] = player.getEyeHeight(player.getPose());
            return heights;
        }

        static double reach(Vec3d eye, Entity entity) {
            return Math.sqrt(boxPointDistanceSq(entity.getBoundingBox(), eye));
        }

        private static boolean valid(ClientPlayerEntity player, Entity entity, Filter filter) {
            if (entity == player || entity.isRemoved()) return false;
            if (filter.livingOnly() && !(entity instanceof LivingEntity)) return false;

            if (entity instanceof LivingEntity living) {
                if (living.isDead() || living.getHealth() <= 0.0f) return false;
            }

            if (!filter.entityTypes().contains(entity.getType())) return false;
            if (nearest(player, entity.getBoundingBox(), filter.grimEyeHeight()) > filter.range()) return false;

            if (!filter.throughWalls() && !player.canSee(entity)) return false;

            if (filter.ignoreNamed() && entity.hasCustomName()) return false;

            if (filter.ignoreNeutral() && isNeutral(entity)) {
                boolean provoked = entity instanceof LivingEntity provokedLiving && isProvoked(provokedLiving, player);
                if (!provoked) return false;
            }

            if (filter.ignoreTamed() && entity instanceof TameableEntity tameable && tameable.isTamed()) return false;

            return true;
        }

        /**
         * 中立生物：不主动与玩家为敌，但被攻击/被激怒后会反击。
         */
        private static boolean isNeutral(Entity entity) {
            return entity instanceof PassiveEntity
                    || entity instanceof EndermanEntity
                    || entity instanceof ZombifiedPiglinEntity
                    || entity instanceof SpiderEntity
                    || entity instanceof PiglinEntity
                    || entity instanceof IronGolemEntity;
        }

        /**
         * 是否已经被激怒：正在攻击某个目标，或刚刚被玩家攻击过。
         */
        private static boolean isProvoked(LivingEntity living, ClientPlayerEntity player) {
            if (living.getAttacker() == player) return true;
            return living.getAttacking() != null;
        }
    }

    // ------------------------------------------------------------------
    // AttackScheduler（完全移植）
    // ------------------------------------------------------------------

    private static final class AttackScheduler {
        private static long lastAttackMs;

        static boolean canAttack(PlayerEntity player, int delayMs) {
            if (delayMs > 0) return System.currentTimeMillis() - lastAttackMs >= delayMs;
            return player.getAttackCooldownProgress(0.5f) >= 0.9f;
        }

        static boolean canAttack(PlayerEntity player, int delayMs, ItemStack weapon) {
            if (weapon == null || weapon.isEmpty()) return canAttack(player, delayMs);
            if (delayMs > 0) return System.currentTimeMillis() - lastAttackMs >= delayMs;

            double speed = attackSpeedOf(player, weapon);
            if (Double.isFinite(speed) && speed > 0.0) {
                speed = Math.max(speed, 0.6);
                double perTick = 20.0 / speed;

                if (Double.isFinite(perTick) && perTick > 0.0) {
                    return elapsedTicks(player) / perTick >= 0.9;
                }
            }

            return player.getAttackCooldownProgress(0.5f) >= 0.9f;
        }

        static double attackSpeedOf(PlayerEntity player, ItemStack stack) {
            double base = player.getAttributeValue(EntityAttributes.ATTACK_SPEED);

            if (stack != null && !stack.isEmpty()) {
                AttributeModifiersComponent modifiers = stack.get(DataComponentTypes.ATTRIBUTE_MODIFIERS);
                return modifiers == null ? base : modifiers.applyOperations(EntityAttributes.ATTACK_SPEED, base, EquipmentSlot.MAINHAND);
            }

            return player.getAttributeBaseValue(EntityAttributes.ATTACK_SPEED);
        }

        static boolean attack(MinecraftClient client, PlayerEntity player, Entity target, int delayMs) {
            if (canAttack(player, delayMs) && canHit(client, target)) {
                client.interactionManager.attackEntity(player, target);
                player.swingHand(Hand.MAIN_HAND);
                markAttacked();
                return true;
            }

            return false;
        }

        static boolean attackNow(MinecraftClient client, PlayerEntity player, Entity target) {
            if (!canHit(client, target)) return false;

            client.interactionManager.attackEntity(player, target);
            player.swingHand(Hand.MAIN_HAND);
            markAttacked();
            return true;
        }

        static boolean attackSilent(MinecraftClient client, PlayerEntity player, Entity target, int weaponSlot) {
            PlayerInventory inventory = player.getInventory();

            if (weaponSlot >= 0 && weaponSlot != inventory.getSelectedSlot()) {
                if (!canHit(client, target)) return false;

                int original = inventory.getSelectedSlot();
                sendSelectedSlot(player, weaponSlot);
                sendAttack(player, target);
                player.attack(target);
                player.swingHand(Hand.MAIN_HAND);
                sendSelectedSlot(player, original);
                markAttacked();
                return true;
            }

            return attackNow(client, player, target);
        }

        private static boolean canHit(MinecraftClient client, Entity target) {
            if (client.interactionManager == null || target == null || target.isRemoved()) return false;

            if (target instanceof LivingEntity living) {
                return !living.isDead() && living.getHealth() > 0.0f;
            }

            return true;
        }

        private static void markAttacked() {
            lastAttackMs = System.currentTimeMillis();
        }

        private static double elapsedTicks(PlayerEntity player) {
            double wall = lastAttackMs <= 0L ? Double.MAX_VALUE : Math.max(0.0, (System.currentTimeMillis() - lastAttackMs) / 50.0);
            float progress = player.getAttackCooldownProgress(0.5f);

            return progress > 0.0f && progress < 1.0f
                ? Math.min(progress * player.getAttackCooldownProgressPerTick(), wall)
                : wall;
        }

        private static void sendSelectedSlot(PlayerEntity player, int slot) {
            if (MeteorClient.mc.getNetworkHandler() != null) {
                MeteorClient.mc.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(slot));
            }
        }

        private static void sendAttack(PlayerEntity player, Entity target) {
            if (MeteorClient.mc.getNetworkHandler() != null) {
                MeteorClient.mc.getNetworkHandler().sendPacket(PlayerInteractEntityC2SPacket.attack(target, player.isSneaking()));
            }
        }
    }

    // ------------------------------------------------------------------
    // GhostHand（完全移植）
    // ------------------------------------------------------------------

    private static final class GhostHand {
        private static final int RESTORE_MAX_ATTEMPTS = 8;
        private static final int RETRY_TICKS = 2;
        private static final int WATCH_TICKS = 10;

        private Integer hotBarRestore;
        private Pending pending;
        private SilentSwap silent;

        void onTickEnd() {
            ClientPlayerEntity player = MeteorClient.mc.player;

            if (player == null || MeteorClient.mc.world == null) {
                forget();
                return;
            }

            if (hotBarRestore != null) {
                int restore = hotBarRestore;
                hotBarRestore = null;
                player.getInventory().setSelectedSlot(restore);
                sendSelectedSlot(player, restore);
            }

            serviceSilent(player);
        }

        boolean hold(ClientPlayerEntity player, WeaponType category, boolean allowInventory, boolean remember) {
            PlayerInventory inventory = player.getInventory();
            int selected = inventory.getSelectedSlot();
            int index = findWeapon(inventory, category, allowInventory);

            if (index < 0) return false;
            if (index == selected) return true;

            if (index < 9) {
                if (pending == null && remember) pending = Pending.hotbar(selected, true);
                setHotbar(player, index);
                return true;
            }

            if (pending != null) return false;

            ScreenHandler handler = player.currentScreenHandler;
            OptionalInt handlerSlot = handler.getSlotIndex(inventory, index);
            if (handlerSlot.isEmpty()) return false;

            int syncId = handler.syncId;
            clickSwap(player, syncId, handlerSlot.getAsInt(), selected);

            pending = Pending.inventory(syncId, handlerSlot.getAsInt(), selected, index, inventory.getStack(index).copy(), remember);
            return true;
        }

        void release(ClientPlayerEntity player) {
            Pending state = pending;
            pending = null;

            if (state == null || player == null || !state.restore()) return;

            if (state.hotbarSlot() >= 0) {
                hotBarRestore = state.hotbarSlot();
            } else if (state.syncId() == player.currentScreenHandler.syncId) {
                silent = new SilentSwap(state.syncId(), state.handlerSlot(), state.hotbarButton(), state.sourceIndex(), state.weapon());
                clickSwap(player, state.syncId(), state.handlerSlot(), state.hotbarButton());
            }
        }

        private void forget() {
            hotBarRestore = null;
            pending = null;
            silent = null;
        }

        Runnable swapInSilent(ClientPlayerEntity player, WeaponType category) {
            PlayerInventory inventory = player.getInventory();
            int index = bestInRange(inventory, category, 9, 36);
            if (index < 0) return null;

            ScreenHandler handler = player.currentScreenHandler;
            OptionalInt handlerSlot = handler.getSlotIndex(inventory, index);
            if (handlerSlot.isEmpty()) return null;

            int selected = inventory.getSelectedSlot();
            int syncId = handler.syncId;

            SilentSwap state = new SilentSwap(syncId, handlerSlot.getAsInt(), selected, index, inventory.getStack(index).copy());
            silent = state;
            clickSwap(player, syncId, handlerSlot.getAsInt(), selected);

            return () -> restoreSilent(player, state);
        }

        private void restoreSilent(ClientPlayerEntity player, SilentSwap state) {
            if (player != null && rebind(player, state)) {
                clickSwap(player, state.syncId, state.handlerSlot, state.hotbarButton);
            }
        }

        boolean silentBusy(ClientPlayerEntity player) {
            SilentSwap state = silent;
            if (state == null) return false;

            if (!rebind(player, state)) {
                silent = null;
                return false;
            }

            return inHand(player, state);
        }

        private void serviceSilent(ClientPlayerEntity player) {
            SilentSwap state = silent;
            if (state == null) return;

            if (!rebind(player, state)) {
                silent = null;
                return;
            }

            if (inHand(player, state)) {
                state.watch = 0;
                if (++state.ticks >= RETRY_TICKS) {
                    state.ticks = 0;
                    if (state.attempts >= RESTORE_MAX_ATTEMPTS) {
                        silent = null;
                    } else {
                        state.attempts++;
                        clickSwap(player, state.syncId, state.handlerSlot, state.hotbarButton);
                    }
                }
            } else if (!inSource(player, state)) {
                silent = null;
            } else if (++state.watch > WATCH_TICKS) {
                silent = null;
            }
        }

        int findHotbarSlot(ClientPlayerEntity player, WeaponType category) {
            return bestInRange(player.getInventory(), category, 0, 9);
        }

        ItemStack findWeaponStack(ClientPlayerEntity player, WeaponType category, boolean allowInventory) {
            int index = findWeapon(player.getInventory(), category, allowInventory);
            return index < 0 ? ItemStack.EMPTY : player.getInventory().getStack(index);
        }

        private static int findWeapon(PlayerInventory inventory, WeaponType category, boolean allowInventory) {
            int slot = bestInRange(inventory, category, 0, 9);
            if (slot < 0 && allowInventory) slot = bestInRange(inventory, category, 9, 36);
            return slot;
        }

        private static int bestInRange(PlayerInventory inventory, WeaponType category, int from, int to) {
            int bestSlot = -1;
            int bestDamage = -1;

            for (int i = from; i < to; i++) {
                ItemStack stack = inventory.getStack(i);
                if (!category.matches(stack)) continue;

                int damage = damageOf(stack);
                if (damage > bestDamage) {
                    bestDamage = damage;
                    bestSlot = i;
                }
            }

            return bestSlot;
        }

        private static int damageOf(ItemStack stack) {
            WeaponComponent weapon = stack.get(DataComponentTypes.WEAPON);
            return weapon == null ? 0 : weapon.itemDamagePerAttack();
        }

        private static boolean rebind(ClientPlayerEntity player, SilentSwap state) {
            ScreenHandler handler = player.currentScreenHandler;
            if (handler.syncId == state.syncId) return true;

            OptionalInt slot = handler.getSlotIndex(player.getInventory(), state.sourceIndex);
            if (slot.isEmpty()) return false;

            state.syncId = handler.syncId;
            state.handlerSlot = slot.getAsInt();
            return true;
        }

        private static boolean inHand(ClientPlayerEntity player, SilentSwap state) {
            return sameWeapon(player.getInventory().getStack(state.hotbarButton), state.weapon);
        }

        private static boolean inSource(ClientPlayerEntity player, SilentSwap state) {
            return sameWeapon(player.getInventory().getStack(state.sourceIndex), state.weapon);
        }

        private static boolean sameWeapon(ItemStack a, ItemStack b) {
            if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
            return a.getItem() == b.getItem() && a.getCount() == b.getCount();
        }

        private static void setHotbar(ClientPlayerEntity player, int slot) {
            player.getInventory().setSelectedSlot(slot);
            sendSelectedSlot(player, slot);
        }

        private static void sendSelectedSlot(PlayerEntity player, int slot) {
            if (MeteorClient.mc.getNetworkHandler() != null) {
                MeteorClient.mc.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(slot));
            }
        }

        private static void clickSwap(ClientPlayerEntity player, int syncId, int handlerSlot, int hotbarButton) {
            if (MeteorClient.mc.interactionManager == null) return;

            boolean sprinting = player.isSprinting();
            if (sprinting) stopSprint(player);

            flushForInventoryAction(player);

            try {
                MeteorClient.mc.interactionManager.clickSlot(syncId, handlerSlot, hotbarButton, SlotActionType.SWAP, player);
            } finally {
                if (sprinting) startSprint(player);
            }
        }

        /**
         * 对应 Aura 的 flushForInventoryAction：背包操作前先补一包空输入，
         * 避免服务器认为玩家还在移动而拒绝这次点击。
         */
        private static void flushForInventoryAction(ClientPlayerEntity player) {
            if (player.input == null || MeteorClient.mc.getNetworkHandler() == null) return;

            PlayerInput input = player.input.playerInput;
            if (input == null || !hasMovement(input)) return;

            PlayerInput empty = new PlayerInput(false, false, false, false, false, false, false);
            MeteorClient.mc.getNetworkHandler().sendPacket(new PlayerInputC2SPacket(empty));

            if (player instanceof ClientPlayerEntityAccessor accessor) accessor.setLastPlayerInput(empty);
        }

        private static boolean hasMovement(PlayerInput input) {
            return input.forward()
                    || input.backward()
                    || input.left()
                    || input.right()
                    || input.jump()
                    || input.sneak()
                    || input.sprint();
        }

        private static void stopSprint(ClientPlayerEntity player) {
            if (MeteorClient.mc.getNetworkHandler() != null) {
                MeteorClient.mc.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(player, ClientCommandC2SPacket.Mode.STOP_SPRINTING));
            }

            player.setSprinting(false);
        }

        private static void startSprint(ClientPlayerEntity player) {
            if (MeteorClient.mc.getNetworkHandler() != null) {
                MeteorClient.mc.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(player, ClientCommandC2SPacket.Mode.START_SPRINTING));
            }

            player.setSprinting(true);
        }

        private record Pending(
            int syncId,
            int handlerSlot,
            int hotbarButton,
            int hotbarSlot,
            int sourceIndex,
            ItemStack weapon,
            boolean restore
        ) {
            static Pending hotbar(int slot, boolean restore) {
                return new Pending(-1, -1, -1, slot, -1, ItemStack.EMPTY, restore);
            }

            static Pending inventory(int syncId, int handlerSlot, int hotbarButton, int sourceIndex, ItemStack weapon, boolean restore) {
                return new Pending(syncId, handlerSlot, hotbarButton, -1, sourceIndex, weapon, restore);
            }
        }

        private static final class SilentSwap {
            int syncId;
            int handlerSlot;
            final int hotbarButton;
            final int sourceIndex;
            final ItemStack weapon;

            int ticks;
            int attempts;
            int watch;

            SilentSwap(int syncId, int handlerSlot, int hotbarButton, int sourceIndex, ItemStack weapon) {
                this.syncId = syncId;
                this.handlerSlot = handlerSlot;
                this.hotbarButton = hotbarButton;
                this.sourceIndex = sourceIndex;
                this.weapon = weapon;
            }
        }
    }

    // ------------------------------------------------------------------
    // ServerMovementState（完全移植）
    // ------------------------------------------------------------------

    private static final class ServerMovementState {
        private static final float ROTATION_EPSILON = 0.01f;
        private static final double MAX_TRUSTED_DISTANCE_SQ = 256.0;

        private ClientPlayerEntity owner;
        private boolean valid;

        private double x;
        private double y;
        private double z;
        private float yaw;
        private float pitch;
        private boolean onGround;
        private boolean horizontalCollision;

        private double fallDistance;
        private boolean spoofing;

        void onMovePacket(PlayerMoveC2SPacket packet) {
            if (spoofing) return;

            ClientPlayerEntity player = MeteorClient.mc.player;
            if (player == null) return;

            ensure(player);

            double previousY = y;

            x = packet.getX(x);
            y = packet.getY(y);
            z = packet.getZ(z);
            yaw = packet.getYaw(yaw);
            pitch = packet.getPitch(pitch);
            onGround = packet.isOnGround();
            horizontalCollision = packet.horizontalCollision();

            updateFall(player, previousY);
        }

        private void ensure(ClientPlayerEntity player) {
            if (owner != player) {
                owner = player;
                valid = false;
            }

            if (valid) {
                Vec3d pos = player.getEntityPos();
                double dx = pos.x - x;
                double dy = pos.y - y;
                double dz = pos.z - z;
                if (dx * dx + dy * dy + dz * dz <= MAX_TRUSTED_DISTANCE_SQ) return;
            }

            Vec3d pos = player.getEntityPos();
            x = pos.x;
            y = pos.y;
            z = pos.z;
            yaw = player.getYaw();
            pitch = player.getPitch();
            onGround = player.isOnGround();
            horizontalCollision = player.horizontalCollision;
            fallDistance = 0.0;
            valid = true;
        }

        private void updateFall(ClientPlayerEntity player, double previousY) {
            if (onGround || resetsFallDistance(player)) {
                fallDistance = 0.0;
                return;
            }

            double delta = previousY - y;
            if (delta > 0.0) fallDistance += delta;
            else if (delta < 0.0) fallDistance = 0.0;
        }

        private static boolean resetsFallDistance(ClientPlayerEntity player) {
            return player.isTouchingWater()
                || player.hasVehicle()
                || player.hasStatusEffect(StatusEffects.SLOW_FALLING)
                || player.hasStatusEffect(StatusEffects.LEVITATION)
                || player.isSwimming()
                || player.isGliding();
        }

        double fallDistance() {
            return fallDistance;
        }

        double x() {
            return x;
        }

        double y() {
            return y;
        }

        double z() {
            return z;
        }

        float yaw() {
            return yaw;
        }

        float pitch() {
            return pitch;
        }

        boolean onGround() {
            return onGround;
        }

        boolean rotationDiffers(float otherYaw, float otherPitch) {
            return Math.abs(otherPitch - pitch) > 0.01f
                || Math.abs(MathHelper.wrapDegrees(otherYaw - yaw)) > 0.01f;
        }

        void spoofFall(ClientPlayerEntity player, double height) {
            ensure(player);

            if (MeteorClient.mc.getNetworkHandler() == null) return;

            spoofing = true;

            try {
                for (int i = 0; i < 4; i++) {
                    MeteorClient.mc.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.PositionAndOnGround(x, y, z, false, false));
                }

                MeteorClient.mc.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.PositionAndOnGround(x, y + height, z, false, false));
                MeteorClient.mc.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.PositionAndOnGround(x, y, z, false, false));
            } finally {
                spoofing = false;
            }
        }

        void onTickEnd() {
            ClientPlayerEntity player = MeteorClient.mc.player;

            if (player == null) {
                fallDistance = 0.0;
            } else if (player.isCrawling()) {
                fallDistance *= 0.5;
            }
        }
    }

    // ------------------------------------------------------------------
    // ESP：EspRenderer / EspFade / EspMode / SonarPulse / SonarGeometry
    // ------------------------------------------------------------------

    private static final class EspRenderer {
        private static final float HALO_PERIOD = 1.9f;
        private static final float HALO_LAG = 0.035f;
        private static final int HALO_SEG = 36;
        private static final double TAU = Math.PI * 2.0;

        private Layer current;
        private Layer previous;
        private ClientWorld world;

        void render(Render3DEvent event, Box box, EspStyle style, EspMode mode, int targetId, boolean throughWalls) {
            long now = System.nanoTime();

            if (MeteorClient.mc.world != world) {
                reset();
                world = MeteorClient.mc.world;
            }

            if (box != null && style != null && targetId >= 0) {
                if (current == null || !current.matches(mode, targetId)) {
                    Layer incoming = previous != null && previous.matches(mode, targetId) ? previous : new Layer(mode, targetId);
                    Layer outgoing = current;

                    if (previous != null && previous != incoming) {
                        if (outgoing != null && !(previous.fade.value(now) > outgoing.fade.value(now))) {
                            previous.dispose();
                        } else {
                            if (outgoing != null) outgoing.dispose();
                            outgoing = previous;
                        }
                    }

                    previous = outgoing;
                    current = incoming;

                    if (previous != null) previous.fade.setVisible(false, now);
                }

                current.box = box;
                current.style = style;
                current.throughWalls = throughWalls;
                current.fade.setVisible(true, now);
            } else {
                if (current != null) current.fade.setVisible(false, now);
                if (previous != null) previous.fade.setVisible(false, now);
            }

            if (previous != null) drawLayer(event, previous, now);
            if (current != null) drawLayer(event, current, now);

            if (previous != null && previous.fade.finished(now)) {
                previous.dispose();
                previous = null;
            }

            if (current != null && current.fade.finished(now)) {
                current.dispose();
                current = null;
            }
        }

        void fadeOut(Render3DEvent event) {
            render(event, null, null, EspMode.HALO, -1, false);
        }

        void clear() {
            reset();
            world = null;
        }

        private void reset() {
            if (current != null) current.dispose();
            if (previous != null) previous.dispose();
            current = null;
            previous = null;
        }

        private void drawLayer(Render3DEvent event, Layer layer, long now) {
            float opacity = layer.fade.value(now);
            if (opacity <= 0.001f) return;

            if (MeteorClient.mc.world != null && (layer == previous || !layer.fade.visible())) {
                Entity entity = MeteorClient.mc.world.getEntityById(layer.target);
                if (entity != null && !entity.isRemoved()) {
                    Vec3d lerped = entity.getLerpedPos(event.tickDelta);
                    layer.box = entity.getBoundingBox().offset(lerped.subtract(entity.getEntityPos()));
                }
            }

            if (layer.box == null || layer.style == null) return;

            Renderer3D renderer = layer.throughWalls ? event.renderer : event.depthRenderer;

            if (layer.mode == EspMode.HALO) {
                drawHalo(renderer, layer.box, layer.style, now, opacity);
            } else {
                layer.sonar.render(renderer, layer.box, layer.style, layer.target, now, opacity);
            }
        }

        private void drawHalo(Renderer3D renderer, Box box, EspStyle style, long now, float opacity) {
            Vec3d center = box.getCenter();
            double halfHeight = (box.maxY - box.minY) * 0.5;
            double amplitude = MathHelper.clamp(style.haloAmplitude(), 0.0f, 1.0f) * halfHeight;
            double radius = Math.max(box.getLengthX(), box.getLengthZ()) * 0.5 + 0.16;
            int tail = Math.max(0, style.haloTail());
            float width = haloWidth(style, center);
            float lagPhase = HALO_LAG / HALO_PERIOD;

            double cycle = 1.9e9;
            double t = (now % (long) cycle) / cycle;

            for (int k = tail; k >= 0; k--) {
                double phase = t - k * lagPhase;
                double ringY = center.y + Math.sin(phase * TAU) * amplitude;
                float fade = 1.0f - k / (tail + 1.0f);

                int alpha = (int) (((style.haloColor().a) & 0xFF) * fade * fade * opacity);
                if (alpha < 3) continue;

                Color color = withAlpha(style.haloColor(), alpha);
                ring(renderer, new Vec3d(center.x, ringY, center.z), radius, color, k == 0 ? width : width * 0.75f, HALO_SEG);

                if (k == 0) {
                    ring(renderer, new Vec3d(center.x, ringY, center.z), radius + 0.05, withAlpha(color, alpha / 3), width * 0.8f, HALO_SEG);
                }
            }
        }

        private float haloWidth(EspStyle style, Vec3d center) {
            double distance = cameraPos().distanceTo(center);
            double scale = MathHelper.clamp(distance / 4.0, 1.0, 8.0);

            return (float) Math.max(0.002, style.thickness() * 0.005 * scale);
        }

        private static void ring(Renderer3D renderer, Vec3d center, double radius, Color color, float width, int segments) {
            if (radius < 0.02 || segments < 3) return;

            Vec3d camera = cameraPos();
            Vec3d prev = null;

            for (int i = 0; i <= segments; i++) {
                double angle = TAU * i / segments;
                Vec3d point = new Vec3d(center.x + radius * Math.cos(angle), center.y, center.z + radius * Math.sin(angle));

                if (prev != null) ribbon(renderer, camera, prev, point, width, color);
                prev = point;
            }
        }

        private static void ribbon(Renderer3D renderer, Vec3d camera, Vec3d from, Vec3d to, float width, Color color) {
            Vec3d forward = to.subtract(from);
            if (forward.lengthSquared() < 1.0E-8) return;

            Vec3d side = forward.normalize().crossProduct(camera.subtract(from));
            if (side.lengthSquared() < 1.0E-8) side = new Vec3d(0.0, 1.0, 0.0).crossProduct(forward.normalize());

            side = side.normalize().multiply(width * 0.5);

            Vec3d a = from.add(side);
            Vec3d b = from.subtract(side);
            Vec3d c = to.subtract(side);
            Vec3d d = to.add(side);

            renderer.quad(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, d.x, d.y, d.z, color);
        }

        private static Color withAlpha(Color color, int alpha) {
            return new Color(color.r, color.g, color.b, MathHelper.clamp(alpha, 0, 255));
        }

        private static Vec3d cameraPos() {
            return MeteorClient.mc.gameRenderer.getCamera().getCameraPos();
        }

        private static final class Layer {
            final EspMode mode;
            final int target;
            final EspFade fade = new EspFade();
            final SonarRenderer sonar = new SonarRenderer();

            Box box;
            EspStyle style;
            boolean throughWalls;

            Layer(EspMode mode, int target) {
                this.mode = mode;
                this.target = target;
            }

            boolean matches(EspMode mode, int target) {
                return this.mode == mode && this.target == target;
            }

            void dispose() {
                sonar.reset();
            }
        }
    }

    private static final class EspFade {
        private static final long FADE_IN = 220_000_000L;
        private static final long FADE_OUT = 260_000_000L;

        private boolean visible;
        private float from;
        private long started;

        void setVisible(boolean next, long now) {
            if (visible == next) return;

            from = value(now);
            visible = next;
            started = now;
        }

        boolean visible() {
            return visible;
        }

        float value(long now) {
            long duration = visible ? FADE_IN : FADE_OUT;
            float t = MathHelper.clamp((now - started) / (float) duration, 0.0f, 1.0f);
            float eased = t * t * (3.0f - 2.0f * t);

            return from + ((visible ? 1.0f : 0.0f) - from) * eased;
        }

        boolean finished(long now) {
            return !visible && value(now) <= 0.001f;
        }
    }

    // ------------------------------------------------------------------
    // 声呐渲染（SonarPulse / SonarGeometry / SonarRenderer）
    // ------------------------------------------------------------------

    private static final class SonarPulse {
        private Object world;
        private int target = -1;
        private long started;
        private double maxRadius;
        private double period;
        private Vec3d origin;

        void update(ClientWorld world, int target, Vec3d center, double maxRadius, double period, long now) {
            if (origin != null && this.world == world && this.target == target
                && Double.compare(this.maxRadius, maxRadius) == 0 && Double.compare(this.period, period) == 0) {
                long duration = (long) (period * 1.0E9);
                long elapsed = now - started;

                if (elapsed >= duration || elapsed < 0) {
                    started = elapsed < 0 ? now : started + elapsed / duration * duration;
                    origin = center;
                }
            } else {
                this.world = world;
                this.target = target;
                this.maxRadius = maxRadius;
                this.period = period;
                this.started = now;
                this.origin = center;
            }
        }

        Vec3d origin() {
            return origin;
        }

        double phase(long now) {
            return MathHelper.clamp((now - started) / (period * 1.0E9), 0.0, 1.0);
        }

        double radius(long now) {
            return Math.min(1.0, phase(now) / 0.82) * maxRadius;
        }

        double opacity(long now) {
            double phase = phase(now);
            double envelope = Math.min(1.0, Math.min(phase / 0.1, (1.0 - phase) / 0.23));

            return envelope * envelope * (3.0 - 2.0 * envelope);
        }

        void reset() {
            origin = null;
            world = null;
        }
    }

    private static final class SonarRenderer {
        private static final long REFRESH_NANOS = 150_000_000L;
        private static final double LIFT = 0.006;

        private final SonarPulse pulse = new SonarPulse();

        private Object cachedWorld;
        private Vec3d cachedOrigin;
        private double cachedRadius = -1.0;
        private long refreshed;
        private List<SonarGeometry.Face> terrain = List.of();

        void reset() {
            pulse.reset();
            cachedWorld = null;
            cachedOrigin = null;
            cachedRadius = -1.0;
            refreshed = 0L;
            terrain = List.of();
        }

        void render(Renderer3D renderer, Box box, EspStyle style, int targetId, long now, float visibility) {
            double maxRadius = MathHelper.clamp(style.sonarRadius(), 0.3f, 6.0f);
            Vec3d center = box.getCenter();

            pulse.update(MeteorClient.mc.world, targetId, center, maxRadius, Math.max(0.4, style.sonarPeriod()), now);

            Vec3d origin = pulse.origin();
            if (origin == null) return;

            double opacity = pulse.opacity(now) * MathHelper.clamp(visibility, 0.0f, 1.0f);
            int alpha = (int) Math.round(style.sonarColor().a * opacity);
            if (alpha < 2) return;

            double radius = pulse.radius(now);

            if (cachedWorld != MeteorClient.mc.world || cachedOrigin == null || cachedOrigin.squaredDistanceTo(origin) > 1.0E-6
                || Double.compare(cachedRadius, maxRadius) != 0 || now - refreshed >= REFRESH_NANOS) {
                terrain = MeteorClient.mc.world == null ? List.of() : collect(origin, maxRadius);
                cachedWorld = MeteorClient.mc.world;
                cachedOrigin = origin;
                cachedRadius = maxRadius;
                refreshed = now;
            }

            double spacing = MathHelper.clamp(style.sonarSpacing(), 0.1f, 2.0f);
            double bandWidth = MathHelper.clamp(spacing * style.thickness() * 0.1, 0.025, 0.6);
            Color color = new Color(style.sonarColor().r, style.sonarColor().g, style.sonarColor().b, MathHelper.clamp(alpha, 0, 255));

            int subdivision = MathHelper.clamp(Math.round(style.sonarSpokes() / 6.0f), 1, 4);

            drawFaces(renderer, terrain, origin, radius, bandWidth, spacing, subdivision, color);
            drawFaces(renderer, SonarGeometry.faces(box), origin, radius, bandWidth, spacing, subdivision, color);
        }

        private void drawFaces(Renderer3D renderer, List<SonarGeometry.Face> faces, Vec3d origin, double radius,
                               double bandWidth, double spacing, int subdivision, Color color) {
            Vec3d camera = MeteorClient.mc.gameRenderer.getCamera().getCameraPos();
            double outer = radius + bandWidth * 2.0;
            double inner = Math.max(0.0, radius - bandWidth * 7.0);

            for (SonarGeometry.Face face : faces) {
                if (!face.facesCamera(camera)) continue;

                double min = face.minimumDistanceSquared(origin);
                double max = face.maximumDistanceSquared(origin);
                if (min > outer * outer || max < inner * inner) continue;

                double spanU = face.maxU() - face.minU();
                double spanV = face.maxV() - face.minV();
                int cells = Math.max(1, subdivision);

                for (int i = 0; i < cells; i++) {
                    double u0 = face.minU() + spanU * i / cells;
                    double u1 = face.minU() + spanU * (i + 1) / cells;

                    for (int j = 0; j < cells; j++) {
                        double v0 = face.minV() + spanV * j / cells;
                        double v1 = face.minV() + spanV * (j + 1) / cells;

                        Vec3d mid = face.point((u0 + u1) * 0.5, (v0 + v1) * 0.5, LIFT);
                        double distance = mid.distanceTo(origin);

                        if (distance > outer || distance < inner) continue;

                        double band = 0.5 + 0.5 * Math.cos(distance / spacing * Math.PI * 2.0);
                        double fade = MathHelper.clamp((outer - distance) / (bandWidth * 4.0), 0.0, 1.0);
                        int alpha = (int) Math.round(color.a * Math.pow(band, 3.0) * fade);

                        if (alpha < 2) continue;

                        Vec3d a = face.point(u0, v0, LIFT);
                        Vec3d b = face.point(u1, v0, LIFT);
                        Vec3d c = face.point(u1, v1, LIFT);
                        Vec3d d = face.point(u0, v1, LIFT);

                        Color shaded = new Color(color.r, color.g, color.b, MathHelper.clamp(alpha, 0, 255));
                        renderer.quad(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, d.x, d.y, d.z, shaded);
                    }
                }
            }
        }

        private static List<SonarGeometry.Face> collect(Vec3d center, double radius) {
            Map<Long, List<Box>> shapes = new HashMap<>();
            int bound = (int) Math.ceil(radius) + 1;
            net.minecraft.util.math.BlockPos middle = net.minecraft.util.math.BlockPos.ofFloored(center);

            List<SonarGeometry.Face> result = new ArrayList<>();

            for (int dx = -bound; dx <= bound; dx++) {
                for (int dy = -bound; dy <= bound; dy++) {
                    for (int dz = -bound; dz <= bound; dz++) {
                        double distanceSq = distanceToCellSquared(center, middle.getX() + dx, middle.getY() + dy, middle.getZ() + dz);
                        if (distanceSq > radius * radius) continue;

                        net.minecraft.util.math.BlockPos pos = middle.add(dx, dy, dz);
                        List<Box> boxes = shape(pos, shapes);
                        if (boxes.isEmpty()) continue;

                        List<Box> occluders = new ArrayList<>(boxes);
                        for (net.minecraft.util.math.Direction direction : net.minecraft.util.math.Direction.values()) {
                            occluders.addAll(shape(pos.offset(direction), shapes));
                        }

                        for (Box box : boxes) {
                            for (SonarGeometry.Face face : SonarGeometry.exposedFaces(box, occluders)) {
                                if (face.minimumDistanceSquared(center) <= radius * radius) result.add(face);
                            }
                        }
                    }
                }
            }

            return SonarGeometry.merge(result);
        }

        private static List<Box> shape(net.minecraft.util.math.BlockPos pos, Map<Long, List<Box>> cache) {
            long key = pos.asLong();
            List<Box> cached = cache.get(key);
            if (cached != null) return cached;

            List<Box> boxes = new ArrayList<>();

            if (MeteorClient.mc.world != null) {
                BlockState state = MeteorClient.mc.world.getBlockState(pos);

                if (!state.isAir()) {
                    VoxelShape shape = state.getCollisionShape(MeteorClient.mc.world, pos);
                    if (!shape.isEmpty()) {
                        for (Box box : shape.getBoundingBoxes()) boxes.add(box.offset(pos.getX(), pos.getY(), pos.getZ()));
                    }
                }
            }

            cache.put(key, boxes);
            return boxes;
        }

        private static double distanceToCellSquared(Vec3d point, int x, int y, int z) {
            double dx = Math.max(x - point.x, Math.max(0.0, point.x - x - 1.0));
            double dy = Math.max(y - point.y, Math.max(0.0, point.y - y - 1.0));
            double dz = Math.max(z - point.z, Math.max(0.0, point.z - z - 1.0));

            return dx * dx + dy * dy + dz * dz;
        }
    }

    private static final class SonarGeometry {
        private static final double EPSILON = 1.0E-7;

        record Face(int axis, int sign, double plane, double minU, double minV, double maxU, double maxV) {
            double coordinate(Vec3d point) {
                return axis == 0 ? point.x : axis == 1 ? point.y : point.z;
            }

            double u(Vec3d point) {
                return axis == 0 ? point.z : point.x;
            }

            double v(Vec3d point) {
                return axis == 1 ? point.z : point.y;
            }

            Vec3d point(double u, double v, double lift) {
                double p = plane + sign * lift;

                return switch (axis) {
                    case 0 -> new Vec3d(p, v, u);
                    case 1 -> new Vec3d(u, p, v);
                    default -> new Vec3d(u, v, p);
                };
            }

            boolean facesCamera(Vec3d camera) {
                return (coordinate(camera) - plane) * sign > EPSILON;
            }

            double minimumDistanceSquared(Vec3d point) {
                return distanceSquared(point, minU, minV);
            }

            double maximumDistanceSquared(Vec3d point) {
                return distanceSquared(point, maxU, maxV);
            }

            private double distanceSquared(Vec3d point, double u, double v) {
                double dc = coordinate(point) - plane;
                double du = u(point) - u;
                double dv = v(point) - v;

                return dc * dc + du * du + dv * dv;
            }
        }

        static List<Face> faces(Box box) {
            List<Face> faces = new ArrayList<>(6);

            faces.add(new Face(0, -1, box.minX, box.minZ, box.minY, box.maxZ, box.maxY));
            faces.add(new Face(0, 1, box.maxX, box.minZ, box.minY, box.maxZ, box.maxY));
            faces.add(new Face(1, -1, box.minY, box.minX, box.minZ, box.maxX, box.maxZ));
            faces.add(new Face(1, 1, box.maxY, box.minX, box.minZ, box.maxX, box.maxZ));
            faces.add(new Face(2, -1, box.minZ, box.minX, box.minY, box.maxX, box.maxY));
            faces.add(new Face(2, 1, box.maxZ, box.minX, box.minY, box.maxX, box.maxY));

            return faces;
        }

        static List<Face> exposedFaces(Box box, List<Box> occluders) {
            List<Face> result = new ArrayList<>();

            for (Face face : faces(box)) {
                List<Face> pieces = new ArrayList<>(List.of(face));

                for (Box other : occluders) {
                    double low = minimum(other, face.axis());
                    double high = maximum(other, face.axis());

                    boolean covers = face.sign() > 0
                        ? low <= face.plane() + EPSILON && high > face.plane() + EPSILON
                        : high >= face.plane() - EPSILON && low < face.plane() - EPSILON;

                    if (!covers) continue;

                    int uAxis = face.axis() == 0 ? 2 : 0;
                    int vAxis = face.axis() == 1 ? 2 : 1;

                    List<Face> next = new ArrayList<>(pieces.size() + 3);
                    for (Face piece : pieces) subtract(piece, minimum(other, uAxis), minimum(other, vAxis), maximum(other, uAxis), maximum(other, vAxis), next);

                    pieces = next;
                    if (pieces.isEmpty()) break;
                }

                result.addAll(pieces);
            }

            return result;
        }

        private static void subtract(Face face, double minU, double minV, double maxU, double maxV, List<Face> result) {
            double u0 = Math.max(face.minU(), minU);
            double u1 = Math.min(face.maxU(), maxU);
            double v0 = Math.max(face.minV(), minV);
            double v1 = Math.min(face.maxV(), maxV);

            if (u1 - u0 <= EPSILON || v1 - v0 <= EPSILON) {
                result.add(face);
                return;
            }

            add(result, face.axis(), face.sign(), face.plane(), face.minU(), face.minV(), u0, face.maxV());
            add(result, face.axis(), face.sign(), face.plane(), u1, face.minV(), face.maxU(), face.maxV());
            add(result, face.axis(), face.sign(), face.plane(), u0, face.minV(), u1, v0);
            add(result, face.axis(), face.sign(), face.plane(), u0, v1, u1, face.maxV());
        }

        private static void add(List<Face> result, int axis, int sign, double plane, double minU, double minV, double maxU, double maxV) {
            if (maxU - minU <= EPSILON || maxV - minV <= EPSILON) return;
            result.add(new Face(axis, sign, plane, minU, minV, maxU, maxV));
        }

        static List<Face> merge(List<Face> faces) {
            return mergeAxis(mergeAxis(faces, true), false);
        }

        private static List<Face> mergeAxis(List<Face> input, boolean horizontal) {
            List<Face> sorted = new ArrayList<>(input);

            sorted.sort((a, b) -> {
                if (a.axis() != b.axis()) return Integer.compare(a.axis(), b.axis());
                if (a.sign() != b.sign()) return Integer.compare(a.sign(), b.sign());
                if (Double.compare(a.plane(), b.plane()) != 0) return Double.compare(a.plane(), b.plane());

                if (horizontal) {
                    if (Double.compare(a.minV(), b.minV()) != 0) return Double.compare(a.minV(), b.minV());
                    if (Double.compare(a.maxV(), b.maxV()) != 0) return Double.compare(a.maxV(), b.maxV());
                    return Double.compare(a.minU(), b.minU());
                }

                if (Double.compare(a.minU(), b.minU()) != 0) return Double.compare(a.minU(), b.minU());
                if (Double.compare(a.maxU(), b.maxU()) != 0) return Double.compare(a.maxU(), b.maxU());
                return Double.compare(a.minV(), b.minV());
            });

            List<Face> result = new ArrayList<>();

            for (Face face : sorted) {
                if (result.isEmpty()) {
                    result.add(face);
                    continue;
                }

                Face last = result.get(result.size() - 1);
                boolean mergeable = last.axis() == face.axis()
                    && last.sign() == face.sign()
                    && Math.abs(last.plane() - face.plane()) <= EPSILON
                    && (horizontal
                    ? Math.abs(last.minV() - face.minV()) <= EPSILON && Math.abs(last.maxV() - face.maxV()) <= EPSILON && Math.abs(last.maxU() - face.minU()) <= EPSILON
                    : Math.abs(last.minU() - face.minU()) <= EPSILON && Math.abs(last.maxU() - face.maxU()) <= EPSILON && Math.abs(last.maxV() - face.minV()) <= EPSILON);

                if (mergeable) {
                    result.set(result.size() - 1, new Face(
                        last.axis(), last.sign(), last.plane(),
                        last.minU(), last.minV(),
                        horizontal ? face.maxU() : last.maxU(),
                        horizontal ? last.maxV() : face.maxV()
                    ));
                } else {
                    result.add(face);
                }
            }

            return result;
        }

        private static double minimum(Box box, int axis) {
            return axis == 0 ? box.minX : axis == 1 ? box.minY : box.minZ;
        }

        private static double maximum(Box box, int axis) {
            return axis == 0 ? box.maxX : axis == 1 ? box.maxY : box.maxZ;
        }
    }
}
