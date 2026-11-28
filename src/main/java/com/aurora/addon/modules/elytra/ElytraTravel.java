package com.aurora.addon.modules.elytra;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.elytra.elytratravel.ContinueFly;
import com.aurora.addon.modules.elytra.elytratravel.EmergencyLanding;
import com.aurora.addon.modules.elytra.elytratravel.Resupply;
import com.aurora.addon.modules.utils.AutoEat;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screen.ProgressScreen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.text.Text;

public class ElytraTravel extends Module {

    // ---------- 目的地 ----------
    private final SettingGroup sgDestination = settings.createGroup("目的地");
    private final Setting<Integer> destinationX = sgDestination.add(new IntSetting.Builder()
            .name("目的地 X 坐标").description("目的地的 X 坐标")
            .min(-30000000).max(30000000).defaultValue(0).build());
    private final Setting<Integer> destinationZ = sgDestination.add(new IntSetting.Builder()
            .name("目的地 Z 坐标").description("目的地的 Z 坐标")
            .min(-30000000).max(30000000).defaultValue(0).build());
    private final Setting<Integer> arrivalDistance = sgDestination.add(new IntSetting.Builder()
            .name("到达判定距离").description("与目的地的水平距离不超过此值时视为到达，开始降落")
            .defaultValue(32).min(1).max(128).sliderRange(1, 128).build());

    // ---------- 装备管理 ----------
    private final SettingGroup sgEquipment = settings.createGroup("装备管理");
    private final Setting<Boolean> autoEquip = sgEquipment.add(new BoolSetting.Builder()
            .name("自动鞘翅").description("模块启用时自动装备鞘翅").defaultValue(true).build());
    private final Setting<Boolean> autoReplace = sgEquipment.add(new BoolSetting.Builder()
            .name("自动更换鞘翅").description("耐久低于阈值时自动更换备用鞘翅").defaultValue(true).build());
    private final Setting<Integer> durabilityThreshold = sgEquipment.add(new IntSetting.Builder()
            .name("鞘翅更换阈值").description("鞘翅剩余耐久低于此值时自动更换")
            .defaultValue(20).min(5).max(400).sliderRange(2, 400).visible(autoReplace::get).build());

    // ---------- 升空 ----------
    private final SettingGroup sgClimb = settings.createGroup("升空");
    private final Setting<Integer> climbFireworkInterval = sgClimb.add(new IntSetting.Builder()
            .name("升空烟花间隔").description("升空阶段每次释放烟花的间隔(tick)")
            .defaultValue(60).min(10).sliderMax(200).build());
    private final Setting<Boolean> climbQuickSwap = sgClimb.add(new BoolSetting.Builder()
            .name("升空鬼手烟花").description("升空时从背包任意位置切换烟花（不只是快捷栏）")
            .defaultValue(true).build());

    // ---------- 降落 ----------
    private final SettingGroup sgLanding = settings.createGroup("降落");
    private final Setting<Integer> landingSearchRadius = sgLanding.add(new IntSetting.Builder()
            .name("降落点搜索半径").description("找不到备用鞘翅时，在多大半径内搜索末地石平台")
            .defaultValue(64).min(16).max(128).sliderRange(16, 128).build());
    private final Setting<Integer> landingArriveDistance = sgLanding.add(new IntSetting.Builder()
            .name("到达判定距离").description("玩家到降落点的距离不超过此值且未滑翔时视为到达")
            .defaultValue(3).min(1).max(16).sliderRange(1, 16).build());

    private final SettingGroup sgStoreResupply = settings.createGroup("补给");
    private final Setting<Integer> minFW = sgStoreResupply.add(new IntSetting.Builder().name("最少烟花数量")
            .description("烟花最低").defaultValue(32).min(1).sliderMax(64).build());
    private final Setting<Integer> minFD = sgStoreResupply.add(new IntSetting.Builder().name("最少食物数量")
            .description("食物最低").defaultValue(32).min(1).sliderMax(64).build());
    private final Setting<Integer> minTotem = sgStoreResupply.add(new IntSetting.Builder().name("最少图腾量")
            .description("图腾最低").defaultValue(3).min(1).sliderMax(64).build());
    private final Setting<Integer> supplyFW = sgStoreResupply.add(new IntSetting.Builder()
            .name("补给烟花组数").description("每次补给烟花的组数").defaultValue(1).min(1).sliderMax(10).build());
    private final Setting<Integer> supplyFD = sgStoreResupply.add(new IntSetting.Builder()
            .name("补给食物组数").description("每次补给食物的组数").defaultValue(1).min(1).sliderMax(10).build());
    private final Setting<Integer> supplyTotem = sgStoreResupply.add(new IntSetting.Builder()
            .name("补给图腾数量").description("每次补给图腾的数量").defaultValue(1).min(1).sliderMax(16).build());
    private final Setting<Integer> xpSupply = sgStoreResupply.add(new IntSetting.Builder().name("XP补给组数")
            .description("经验瓶补给组数").defaultValue(3).min(1).max(6).build());
    private final Setting<String> name = sgStoreResupply.add(new StringSetting.Builder().name("补给潜影盒名称")
            .description("补给潜影盒名称").defaultValue("补给盒").build());
    private final Setting<Integer> xpIV = sgStoreResupply.add(new IntSetting.Builder().name("XP投掷间隔")
            .description("经验瓶间隔(tick)").defaultValue(5).min(2).sliderMax(40).build());
    private final Setting<Integer> placeRange = sgStoreResupply.add(new IntSetting.Builder().name("潜影盒放置距离")
            .description("放置潜影盒距离").defaultValue(4).min(1).max(6).build());

    // ---------- 低高度下线 ----------
    private final SettingGroup sgMinHeightLog = settings.createGroup("低高度下线");
    private final Setting<Boolean> autoMinHeightLog = sgMinHeightLog.add(new BoolSetting.Builder()
            .name("启用低高度下线").description("玩家高度低于指定高度时自动下线").defaultValue(false).build());
    private final Setting<Integer> minYToLog = sgMinHeightLog.add(new IntSetting.Builder()
            .name("最低 Y 高度").description("低于此 Y 坐标退出游戏")
            .defaultValue(40).min(-64).max(320).sliderMin(-64).sliderMax(320)
            .visible(autoMinHeightLog::get).build());
    private final Setting<String> messageWhenLog = sgMinHeightLog.add(new StringSetting.Builder()
            .name("退出显示消息").description("退出时显示的信息")
            .defaultValue("高度低于设定值，自动断开").visible(autoMinHeightLog::get).build());

    private final SettingGroup sgAutoEat = settings.createGroup("自动吃");
    private final Setting<Boolean> enableAutoEat = sgAutoEat.add(new BoolSetting.Builder()
            .name("启用自动吃").description("饥饿值低于阈值时吃").defaultValue(true).build());
    private final Setting<Integer> minHunger = sgAutoEat.add(new IntSetting.Builder()
            .name("饥饿阈值").description("低于此阈值时，会在 P40 巡航时吃金萝卜").defaultValue(18).min(1).max(20).sliderMin(1).sliderMax(20).build());

    // ---------- 状态 ----------
    private boolean autoMinHeightLog_fired;
    private long lastReplaceTime = 0;
    /** 当前 EmergencyLanding 是否为"到达目的地"触发（到达后关闭模块而非补给） */
    private boolean landingForArrival;

    private static final int CHEST_SLOT = 38;          // 胸甲槽
    private static final int ARMOR_CHEST = 2;          // toArmor(2)
    private static final long REPLACE_COOLDOWN_MS = 2000;
    private final EmergencyLanding emergencyLanding = new EmergencyLanding();
    private Resupply resupply;
    private ContinueFly continueFly;
    private final AutoEat autoEat = AutoEat.INSTANCE;

    public ElytraTravel() {
        super(Aurora.CATEGORYELYTRA, "末地自动鞘翅飞行",
                "指定一个目标点，然后使用鞘翅飞至指定地点，自动补给。");
    }

    @Override
    public void onActivate() {
        if (mc.world == null || mc.player == null) { toggle(); return; }
        autoMinHeightLog_fired = false;
        emergencyLanding.reset();
        lastReplaceTime = 0;
        landingForArrival = false;
        if (resupply != null) { resupply.reset(); resupply = null; }
        if (continueFly != null) { continueFly.reset(); continueFly = null; }
        if (autoEquip.get()) equipElytra();
        if (!mc.player.isGliding()) {
            info("开始升空");
            continueFly = newContinueFly();
            continueFly.start();
        }
    }

    @Override
    public void onDeactivate() {
        autoMinHeightLog_fired = false;
        emergencyLanding.reset();
        landingForArrival = false;
        if (resupply != null) { resupply.reset(); resupply = null; }
        if (continueFly != null) { continueFly.reset(); continueFly = null; }
    }

    @EventHandler
    private void tick(TickEvent.Pre e) {
        if (mc.player == null || mc.world == null) return;
        ClientPlayerEntity player = mc.player;

        // 1. 低高度下线（优先）
        if (autoMinHeightLog.get() && !autoMinHeightLog_fired && player.getY() < minYToLog.get()) {
            autoMinHeightLog_fired = true;
            String msg = messageWhenLog.get();
            if (msg == null || msg.isBlank()) msg = "高度低于设定值，自动断开";
            info(msg);
            if (mc.getNetworkHandler() != null) {
                mc.getNetworkHandler().getConnection().disconnect(Text.literal(msg));
                mc.disconnect(new ProgressScreen(true), false);
                mc.setScreen(new MultiplayerScreen(new TitleScreen()));
            }
            return;
        }

        // 2. 补给阶段：接管 tick，屏蔽飞行逻辑，但不关闭模块
        if (resupply != null) {
            if (resupply.tick()) {
                info("补给完成，开始升空至 Y=320");
                resupply = null;
                continueFly = newContinueFly();
                continueFly.start();
            }
            return;
        }

        // 2.5 升空阶段
        if (continueFly != null) {
            if (continueFly.preTick()) {
                info("升空完成，继续飞行");
                continueFly = null;
            }
            return;
        }

        // 3. 降落（紧急降落 / 到达目的地降落）
        if (emergencyLanding.isActive()) {
            checkEmergencyElytraReplace(player);
            EmergencyLanding.Result r = emergencyLanding.tick(player);
            if (r == EmergencyLanding.Result.ARRIVED) {
                if (landingForArrival) {
                    info("已到达目的地并完成降落，关闭模块");
                    emergencyLanding.reset();
                    landingForArrival = false;
                    toggle();
                } else {
                    info("到达紧急降落点，开始补给");
                    emergencyLanding.reset();
                    startResupply();
                }
            }
            return;
        }

        // 4. 普通飞行逻辑
        // 4.1 到达目的地判定（水平距离，不管 Y）
        double dx = destinationX.get() + 0.5 - player.getX();
        double dz = destinationZ.get() + 0.5 - player.getZ();
        double horizDist = Math.sqrt(dx * dx + dz * dz);

        if (horizDist <= arrivalDistance.get()) {
            info("已到达目的地水平范围，开始降落");
            landingForArrival = true;

            // 降落前关闭 ElytraInfiniteFlight，避免它继续放烟花/强制爬升
            ElytraInfiniteFlight eif = Modules.get().get(ElytraInfiniteFlight.class);
            if (eif != null && eif.isActive()) {
                eif.toggle();
            }

            emergencyLanding.start(player,
                    landingSearchRadius.get(),
                    landingArriveDistance.get(),
                    this::info);
            return;
        }

        // 4.2 鞘翅维护
        if (autoReplace.get()) {
            checkAndReplaceElytra(player);
        }

        // 4.3 转向目的地（只设 yaw，pitch 由 ElytraInfiniteFlight 维持）
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        player.setYaw(yaw);

        if (autoEat.isIdle() && needAutoEat()) {
            autoEat.start();
        }
    }

    private boolean needAutoEat() {
        if (!enableAutoEat.get()) return false;
        if (mc.player == null) return false;

        ElytraInfiniteFlight eif = Modules.get().get(ElytraInfiniteFlight.class);
        if (eif == null || !eif.isActive()) return false;

        return mc.player.getHungerManager().getFoodLevel() < minHunger.get();
    }

    @EventHandler
    private void postTick(TickEvent.Post e) {
        if (continueFly != null) {
            continueFly.postTick();
        }
    }

    private ContinueFly newContinueFly() {
        return new ContinueFly(this::info, this::warning, this::error,
                climbFireworkInterval::get, climbQuickSwap::get);
    }

    private void startResupply() {
        Resupply.Config cfg = new Resupply.Config(
                minFW.get(), minFD.get(), minTotem.get(),
                supplyFW.get(), supplyFD.get(), xpSupply.get(), supplyTotem.get(),
                name.get(), placeRange.get(), xpIV.get(), durabilityThreshold.get()
        );
        resupply = new Resupply(cfg,
                this::info,
                this::warning,
                this::error);
        resupply.start();
    }

    // ==================== 鞘翅装备 / 更换 ====================

    private void equipElytra() {
        ClientPlayerEntity player = mc.player;
        if (player == null) return;

        ItemStack chest = player.getInventory().getStack(CHEST_SLOT);
        if (chest.getItem() == Items.ELYTRA) return;

        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getStack(i);
            if (stack.getItem() == Items.ELYTRA) {
                InvUtils.move().from(i).toArmor(ARMOR_CHEST);
                return;
            }
        }
        warning("背包中没有鞘翅！");
    }

    /**
     * 紧急降落期间的鞘翅兜底：耐久 <= 2 且背包里有耐久 > 2 的鞘翅时更换。
     * 不依赖 durabilityThreshold 设置，硬编码阈值 2。
     * 换鞘翅不会打断滑翔，无需重新起飞。
     */
    private void checkEmergencyElytraReplace(ClientPlayerEntity player) {
        long now = System.currentTimeMillis();
        if (now - lastReplaceTime < REPLACE_COOLDOWN_MS) return;

        ItemStack chest = player.getInventory().getStack(CHEST_SLOT);
        if (chest.getItem() != Items.ELYTRA) return;

        int remaining = chest.getMaxDamage() - chest.getDamage();
        if (remaining > 2) return;

        int slot = findNewElytraAbove(2);
        if (slot == -1) return;   // 没有可换的，继续降落，不刷屏

        InvUtils.move().from(slot).toArmor(ARMOR_CHEST);
        lastReplaceTime = now;
        warning("紧急降落中鞘翅耐久仅剩 %d，已更换备用鞘翅！", remaining);
    }

    private void checkAndReplaceElytra(ClientPlayerEntity player) {
        long now = System.currentTimeMillis();
        if (now - lastReplaceTime < REPLACE_COOLDOWN_MS) return;

        ItemStack chest = player.getInventory().getStack(CHEST_SLOT);
        if (chest.getItem() != Items.ELYTRA) return;

        int remaining = chest.getMaxDamage() - chest.getDamage();
        int threshold = durabilityThreshold.get();

        if (remaining > threshold) return;

        int slot = findNewElytra();
        if (slot == -1) {
            warning("鞘翅耐久不足（剩余 %d），但背包中没有耐久足够的备用鞘翅！", remaining);
            emergencyLanding.start(player,
                    landingSearchRadius.get(),
                    landingArriveDistance.get(),
                    this::info);
            ElytraInfiniteFlight eif = Modules.get().get(ElytraInfiniteFlight.class);
            if (eif != null && eif.isActive()) {
                eif.toggle();
            }
            return;
        }

        boolean wasGliding = player.isGliding();

        // 2. 换鞘翅
        InvUtils.move().from(slot).toArmor(ARMOR_CHEST);
        lastReplaceTime = now;
        warning("鞘翅耐久不足（剩余 %d），已自动更换！", remaining);

        // 3. 原本在滑翔 -> 尝试重新起飞
        if (wasGliding && player.fallDistance > 0.2f && mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendPacket(
                    new ClientCommandC2SPacket(player, ClientCommandC2SPacket.Mode.START_FALL_FLYING)
            );
        }
    }

    private int findNewElytra() {
        return findNewElytraAbove(durabilityThreshold.get());
    }

    private int findNewElytraAbove(int threshold) {
        ClientPlayerEntity player = mc.player;
        if (player == null) return -1;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getStack(i);
            if (stack.getItem() == Items.ELYTRA) {
                int remaining = stack.getMaxDamage() - stack.getDamage();
                if (remaining > threshold) return i;
            }
        }
        return -1;
    }

}