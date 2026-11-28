package com.aurora.addon.modules.elytra;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.elytra.elytracollect.*;
import com.aurora.addon.modules.utils.AutoEat;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screen.ProgressScreen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.registry.RegistryKey;
import net.minecraft.text.Text;
import net.minecraft.world.World;

public class ElytraCollect extends Module {
    private final SettingGroup sgLadderFinder = settings.createGroup("末地船查找");
    private final Setting<SettingColor> color = sgLadderFinder.add(new ColorSetting.Builder()
            .name("梯子渲染颜色").description("展示框高亮颜色").defaultValue(new SettingColor(255, 180, 0, 100)).build());
    private final Setting<Integer> lockPointOffset = sgLadderFinder.add(new IntSetting.Builder()
            .name("锁定点偏移量").description("锁定点向梯子后方偏移多少").defaultValue(6).min(0).max(12).build());
    private final Setting<Integer> blacklistRadius = sgLadderFinder.add(new IntSetting.Builder()
            .name("黑名单判定半径").description("梯子落点与黑名单坐标相距此范围内则视为已处理").defaultValue(80).min(10).sliderMax(300).build());

    private final SettingGroup sgLockStart = settings.createGroup("锁定降落");
    private final Setting<Integer> aimAbove = sgLockStart.add(new IntSetting.Builder()
            .name("锁定点高度向上偏移量").description("在目标坐标上方多少格创建锁定点").defaultValue(30).min(5).max(100).build());
    private final Setting<Integer> descendRadius = sgLockStart.add(new IntSetting.Builder()
            .name("进入下降模式的半径").description("距锁定点XZ此范围内Y轴跟随下降").defaultValue(8).min(2).max(30).build());
    private final Setting<Integer> descendHeight = sgLockStart.add(new IntSetting.Builder()
            .name("进入下降模式的垂直容差").description("距锁定点Y轴此范围内进入下降模式").defaultValue(3).min(2).max(50).build());
    private final Setting<Integer> arriveDistance = sgLockStart.add(new IntSetting.Builder()
            .name("到达判定的水平阈值").description("距梯子链坐标XZ此范围内关闭模块").defaultValue(3).min(1).max(20).build());
    private final Setting<Integer> arriveHeight = sgLockStart.add(new IntSetting.Builder()
            .name("到达判定的垂直阈值").description("距梯子链坐标Y轴此范围内关闭模块").defaultValue(4).min(1).max(20).build());
    private final Setting<Boolean> autoFirework = sgLockStart.add(new BoolSetting.Builder()
            .name("自动释放烟花").description("玩家高度低于锁定点时自动释放烟花").defaultValue(true).build());
    private final Setting<Integer> fireworkInterval = sgLockStart.add(new IntSetting.Builder()
            .name("烟花释放间隔").description("烟花释放间隔(tick)").defaultValue(60).min(10).sliderMax(200).visible(autoFirework::get).build());
    private final Setting<Boolean> quickSwap = sgLockStart.add(new BoolSetting.Builder()
            .name("鬼手烟花").description("从背包任意位置切换烟花（不只是快捷栏）").defaultValue(true).visible(autoFirework::get).build());

    private final SettingGroup sgItemFrameSearch = settings.createGroup("展示框查找");
    private final Setting<Boolean> showRender = sgItemFrameSearch.add(new BoolSetting.Builder()
            .name("展示框渲染").description("渲染最近的展示框").defaultValue(true).build());
    private final Setting<ShapeMode> shapeMode = sgItemFrameSearch.add(new EnumSetting.Builder<ShapeMode>()
            .name("渲染模式").description("渲染模式").defaultValue(ShapeMode.Both).visible(showRender::get).build());
    private final Setting<SettingColor> frameColor = sgItemFrameSearch.add(new ColorSetting.Builder()
            .name("渲染颜色").description("展示框渲染颜色").defaultValue(new SettingColor(0, 255, 255, 100)).visible(showRender::get).build());
    private final Setting<Boolean> saveToFile = sgItemFrameSearch.add(new BoolSetting.Builder()
            .name("保存到文件").description("保存到文件").defaultValue(true).build());

    private final SettingGroup sgStoreResupply = settings.createGroup("补给");
    private final Setting<Boolean> enFW = sgStoreResupply.add(new BoolSetting.Builder()
            .name("启用烟花补给").description("烟花补给").defaultValue(true).build());
    private final Setting<Boolean> enFD = sgStoreResupply.add(new BoolSetting.Builder()
            .name("启用食物补给").description("食物补给").defaultValue(true).build());
    private final Setting<Boolean> enTT = sgStoreResupply.add(new BoolSetting.Builder()
            .name("启用图腾补给").description("图腾补给").defaultValue(true).build());
    private final Setting<Boolean> enRP = sgStoreResupply.add(new BoolSetting.Builder()
            .name("启用鞘翅修复").description("鞘翅修复（使用XP）").defaultValue(true).build());
    private final Setting<Integer> minFW = sgStoreResupply.add(new IntSetting.Builder().name("最少烟花数量")
            .description("烟花最低").defaultValue(32).min(1).sliderMax(64).visible(enFW::get).build());
    private final Setting<Integer> minFD = sgStoreResupply.add(new IntSetting.Builder().name("最少食物数量")
            .description("食物最低").defaultValue(32).min(1).sliderMax(64).visible(enFD::get).build());
    private final Setting<Integer> minDur = sgStoreResupply.add(new IntSetting.Builder().name("最少鞘翅耐久(%)")
            .description("鞘翅耐久%").defaultValue(40).min(1).max(100).visible(enRP::get).build());
    private final Setting<Integer> minTotem = sgStoreResupply.add(new IntSetting.Builder().name("最少图腾量")
            .description("图腾最低").defaultValue(3).min(1).sliderMax(64).visible(enTT::get).build());
    private final Setting<Integer> fwSupply = sgStoreResupply.add(new IntSetting.Builder().name("烟花补给数量（组）")
            .description("烟花补给组数").defaultValue(3).min(1).max(6).visible(enFW::get).build());
    private final Setting<Integer> fdSupply = sgStoreResupply.add(new IntSetting.Builder().name("食物补给数量（组）")
            .description("食物补给组数").defaultValue(3).min(1).max(6).visible(enFD::get).build());
    private final Setting<Integer> xpSupply = sgStoreResupply.add(new IntSetting.Builder().name("XP补给数量（组）")
            .description("经验瓶补给组数").defaultValue(3).min(1).max(6).visible(enRP::get).build());
    private final Setting<Integer> totemSupply = sgStoreResupply.add(new IntSetting.Builder().name("图腾补给数量")
            .description("图腾补给数量").defaultValue(3).min(1).sliderMax(64).visible(enTT::get).build());
    private final Setting<String> name = sgStoreResupply.add(new StringSetting.Builder().name("补给潜影盒名称")
            .description("补给潜影盒名称").defaultValue("补给盒").build());
    private final Setting<Integer> xpIV = sgStoreResupply.add(new IntSetting.Builder().name("XP投掷间隔")
            .description("经验瓶间隔(tick)").defaultValue(10).min(2).sliderMax(40).build());
    private final Setting<Integer> placeRange = sgStoreResupply.add(new IntSetting.Builder().name("潜影盒放置距离")
            .description("放置潜影盒距离").defaultValue(4).min(1).max(6).build());

    private final SettingGroup sgStowElytra = settings.createGroup("储存鞘翅");
    private final Setting<String> boxName = sgStowElytra.add(new StringSetting.Builder()
            .name("存鞘翅的潜影盒名称").description("储存鞘翅的潜影盒名称").defaultValue("潜影盒").build());

    private final SettingGroup sgRun = settings.createGroup("寻路起飞");
    private final Setting<Integer> addY = sgRun.add(new IntSetting.Builder()
            .name("展示框上几格作为目标点").description("展示框Y上加几格").defaultValue(6).min(1).max(20).build());

    private  final SettingGroup sgLockEnd = settings.createGroup("锁定起飞");
    private final Setting<Integer> EaimAbove = sgLockEnd.add(new IntSetting.Builder()
            .name("在指定位置上方多少格创建锁定点").description("在目标坐标上方多少格创建锁定点").defaultValue(135).min(10).sliderMax(200).build());
    private final Setting<Integer> EarriveDistance = sgLockEnd.add(new IntSetting.Builder()
            .name("到达判定阈值").description("距锁定点此范围内写入黑名单并关闭").defaultValue(4).min(1).max(20).build());
    private final Setting<Integer> EfireworkInterval = sgLockEnd.add(new IntSetting.Builder()
            .name("烟花释放间隔").description("烟花释放间隔(tick)").defaultValue(60).min(10).sliderMax(200).build());
    private final Setting<Boolean> EquickSwap = sgLockEnd.add(new BoolSetting.Builder()
            .name("鬼手烟花").description("从背包任意位置切换烟花").defaultValue(true).build());

    private final SettingGroup sgGeneral = settings.createGroup("路径点锁定");
    private final Setting<Boolean> lockYaw = sgGeneral.add(new BoolSetting.Builder()
            .name("水平锁定").description("锁定水平视角到目标路径点").defaultValue(true).build());
    private final Setting<Boolean> lockPitch = sgGeneral.add(new BoolSetting.Builder()
            .name("垂直锁定").description("锁定垂直视角为水平方向").defaultValue(false).build());

    private final SettingGroup sgAutoRestart = settings.createGroup("自动重启");
    private final Setting<Integer> arStartupDelay = sgAutoRestart.add(new IntSetting.Builder()
            .name("启动延迟(tick)").description("模块开启或维度切进末地后延迟多少tick再启动").defaultValue(60).min(20).sliderMax(200).build());
    private final Setting<Integer> arMaxRestarts = sgAutoRestart.add(new IntSetting.Builder()
            .name("最大连续重启次数").description("连续失败多少次后停止自动重启（关闭再开启可重置）").defaultValue(5).min(1).sliderMax(20).build());
    private final Setting<Integer> arFlyToY = sgAutoRestart.add(new IntSetting.Builder()
            .name("升空目标Y").description("不在末地船且未滑翔时，先升空到这个Y坐标再进入后续").defaultValue(280).min(100).max(320).build());
    private final Setting<Integer> arFlyTimeout = sgAutoRestart.add(new IntSetting.Builder()
            .name("升空超时(tick)").description("升空超过这个tick仍未到达则强制进入后续").defaultValue(600).min(100).sliderMax(1800).build());

    private final SettingGroup sgMinHeightLog = settings.createGroup("低高度下线");
    private final Setting<Boolean> autoMinHeightLog = sgMinHeightLog.add(new BoolSetting.Builder()
            .name("启用低高度下线").description("玩家高度低于指定高度时自动下线").defaultValue(false).build());
    private final Setting<Integer> minYToLog = sgMinHeightLog.add(new IntSetting.Builder()
            .name("最低 Y 高度").description("低于此 Y 坐标退出游戏").defaultValue(40).min(-64).max(320).sliderMin(-64).sliderMax(320)
            .visible(autoMinHeightLog::get).build());
    private final Setting<String> messageWhenLog = sgMinHeightLog.add(new StringSetting.Builder()
            .name("退出显示消息").description("退出时显示的信息").defaultValue("高度低于设定值，自动断开").visible(autoMinHeightLog::get).build());

    private final SettingGroup sgAutoEat = settings.createGroup("自动吃");
    private final Setting<Boolean> enableAutoEat = sgAutoEat.add(new BoolSetting.Builder()
            .name("启用自动吃").description("饥饿值低于阈值时吃").defaultValue(true).build());
    private final Setting<Integer> minHunger = sgAutoEat.add(new IntSetting.Builder()
            .name("饥饿阈值").description("低于此阈值时，会在 P40 巡航时吃金萝卜").defaultValue(18).min(1).max(20).sliderMin(1).sliderMax(20).build());

    private final SettingGroup sgLogControl = settings.createGroup("日志设置");
    private final Setting<Boolean> printInfo = sgLogControl.add(new BoolSetting.Builder()
            .name("游戏内打印日志").description("在游戏界面打印实时进度").defaultValue(true).build());
    private final Setting<Boolean> printError = sgLogControl.add(new BoolSetting.Builder()
            .name("游戏内打印错误").description("当进度发生错误时，输出至游戏界面").defaultValue(true).build());
    private final Setting<Boolean> logInfo = sgLogControl.add(new BoolSetting.Builder()
            .name("日志输出").description("输出日志到 ./log 中").defaultValue(true).build());
    private final Setting<Boolean> logError = sgLogControl.add(new BoolSetting.Builder()
            .name("错误输出").description("当进度发生错误时，输出至 ./log 中").defaultValue(true).build());

    public static ElytraCollect cfg() {
        Modules m = Modules.get();
        return m == null ? null : m.get(ElytraCollect.class);
    }

    // ── EndShipFinder ──
    public SettingColor ladderColor()  { return color.get(); }
    public int lockPointOffset() {return lockPointOffset.get();}
    public int blacklistRadius() { return blacklistRadius.get(); }

    // ── ItemFrameSearch ──
    public boolean  ifShowRender()     { return showRender.get(); }
    public ShapeMode ifShapeMode()     { return shapeMode.get(); }
    public SettingColor ifFrameColor() { return frameColor.get(); }
    public boolean  ifSaveToFile()     { return saveToFile.get(); }

    // ── LockStart ──
    public int      lockStartAimAbove()         { return aimAbove.get(); }
    public int      lockStartDescendRadius()    { return descendRadius.get(); }
    public int      lockStartDescendHeight()    { return descendHeight.get(); }
    public int      lockStartArriveDistance()   { return arriveDistance.get(); }
    public int      lockStartArriveHeight()     { return arriveHeight.get(); }
    public boolean  lockStartAutoFirework()     { return autoFirework.get(); }
    public int      lockStartFireworkInterval() { return fireworkInterval.get(); }
    public boolean  lockStartQuickSwap()        { return quickSwap.get(); }

    // ── LockEnd ──
    public int      lockEndAimAbove()          { return EaimAbove.get(); }
    public int      lockEndArriveDistance()    { return EarriveDistance.get(); }
    public int      lockEndFireworkInterval()  { return EfireworkInterval.get(); }
    public boolean  lockEndQuickSwap()         { return EquickSwap.get(); }

    // ── StoreResupply ──
    public boolean  storeEnFW()       { return enFW.get(); }
    public boolean  storeEnFD()       { return enFD.get(); }
    public boolean  storeEnTT()       { return enTT.get(); }
    public boolean  storeEnRP()       { return enRP.get(); }
    public int      storeMinFW()      { return minFW.get(); }
    public int      storeMinFD()      { return minFD.get(); }
    public int      storeMinDur()     { return minDur.get(); }
    public int      storeMinTotem()   { return minTotem.get(); }
    public int      storeFwSupply()   { return fwSupply.get(); }
    public int      storeFdSupply()   { return fdSupply.get(); }
    public int      storeXpSupply()   { return xpSupply.get(); }
    public int      storeTotemSupply(){ return totemSupply.get(); }
    public String   storeBoxName()    { return name.get(); }
    public int      storeXpInterval() { return xpIV.get(); }
    public int      storePlaceRange() { return placeRange.get(); }

    // ── StowElytra ──
    public String   stowBoxName()     { return boxName.get(); }

    // ── Run ──
    public int      runAddY()         { return addY.get(); }

    // ── WaypointLock ──
    public boolean  waypointLockYaw()   { return lockYaw.get(); }
    public boolean  waypointLockPitch() { return lockPitch.get(); }

    // ── AutoRestart ──
    public int      autoRestartStartupDelay() { return arStartupDelay.get(); }
    public int      autoRestartMaxCount()     { return arMaxRestarts.get(); }
    public int      autoRestartFlyToY()       { return arFlyToY.get(); }
    public int      autoRestartFlyTimeout()   { return arFlyTimeout.get(); }

    // ——— 模块消息 ———
    public void info(String msg){
        if(logInfo.get())
            System.out.println("[ElytraCollect][INFO] " + msg);
        if (mc != null && mc.player != null && printInfo.get())
            super.info(msg);
    }
    public void error(String msg){
        if(logError.get())
            System.out.println("[ElytraCollect][ERROR] " + msg);
        if (mc != null && mc.player != null && printError.get())
            super.error(msg);
    }

    public void setSlotAndSync(int target) {
        if (mc.player == null) return;
        if (target < 0 || target > 8) return;

        int current = mc.player.getInventory().getSelectedSlot();
        if (current == target) return;

        // 使用 InvUtils.swap，让 Meteor 统一管理状态
        // 第二个参数为 false，表示你不需要它自动帮你换回来
        InvUtils.swap(target, false);
    }

    private boolean autoMinHeightLog_fired;
    private RegistryKey<World> lastDim;
    private final AutoEat autoEat = AutoEat.INSTANCE;

    public ElytraCollect() {

        super(Aurora.CATEGORYELYTRA, "自动收集鞘翅", "鞘翅，找找找！需提前使用计算路线。");
        AutoEat.INSTANCE.configure(
                enableAutoEat::get,
                minHunger::get,
                () -> error("[自动吃]背包中没有金萝卜")
        );
    }

    @Override
    public void onActivate() {
        if (mc.world == null || mc.player == null) { toggle(); return; }
        autoMinHeightLog_fired = false;
        lastDim = mc.world.getRegistryKey();
        autoEat.stop();
        // 如果当前就在末地，直接触发 AutoRestart
        if (mc.world.getRegistryKey() == World.END) {
            AutoRestart ar = Modules.get().get(AutoRestart.class);
            if (ar != null && !ar.isActive()) ar.toggle();
        }
    }
    @Override
    public void onDeactivate() {
        autoEat.stop();
        autoMinHeightLog_fired = false;

        Modules modules = Modules.get();
        // 本插件模块
        toggleIfActive(modules, StoreResupply.class);
        toggleIfActive(modules, StowElytra.class);
        toggleIfActive(modules, WaypointLock.class);
        toggleIfActive(modules, LockStart.class);
        toggleIfActive(modules, LockEnd.class);
        toggleIfActive(modules, ElytraInfiniteFlight.class);
        toggleIfActive(modules, Run.class);
        toggleIfActive(modules, ItemFrameSearch.class);
        toggleIfActive(modules, AutoRestart.class);
        toggleIfActive(modules, EndShipFinder.class);
        if (mc.player != null) {
            mc.options.jumpKey.setPressed(false);
            mc.options.useKey.setPressed(false);
        }
    }

    private void toggleIfActive(Modules modules, Class<? extends Module> clazz) {
        Module m = modules.get(clazz);
        if (m != null && m.isActive()) {
            m.toggle();
        }
    }

    @EventHandler
    void tick(TickEvent.Pre e) {
        if (mc.player == null || mc.world == null || autoMinHeightLog_fired) return;

        Module endShipFinder = Modules.get().get(EndShipFinder.class);
        if (endShipFinder != null && !endShipFinder.isActive()) {
            endShipFinder.toggle();
        }

        // 维度切换检测
        var now = mc.world.getRegistryKey();
        if (lastDim != now) {
            boolean enteredEnd = (now == World.END);
            lastDim = now;
            if (enteredEnd) {
                AutoRestart ar = Modules.get().get(AutoRestart.class);
                if (ar != null && !ar.isActive()) ar.toggle();
            }
        }

        if (( mc.player.getY() < minYToLog.get() ) && autoMinHeightLog.get()) {
            autoMinHeightLog_fired = true;
            info(messageWhenLog.get());
            if (mc.getNetworkHandler() != null) {
                mc.getNetworkHandler().getConnection().disconnect(Text.literal(messageWhenLog.get()));
                mc.disconnect(new ProgressScreen(true), false);
                mc.setScreen(new MultiplayerScreen(new TitleScreen()));
            }
            toggle();
            return;
        }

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
}
