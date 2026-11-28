package com.aurora.addon.modules.production.automine;

import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.ItemListSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.Settings;
import net.minecraft.item.Item;
import net.minecraft.item.Items;

import java.util.List;

/**
 * 自动挖矿的全部设置项。
 *
 * <p>从主模块里拆出来，AutoMine 只负责装配和状态机，界面上的设置分组保持不变。
 */
public class AutoMineConfig {

    public final SettingGroup sgGeneral;
    public final SettingGroup sgStore;
    public final SettingGroup sgMisc;

    // ==================== 挖矿 ====================

    public final Setting<MiningMode> mode;
    public final Setting<Boolean> debrisYRange;
    public final Setting<Boolean> autoCompress;
    public final Setting<Boolean> autoStore;
    public final Setting<Integer> pickaxeThreshold;
    public final Setting<Boolean> autoRepair;
    public final Setting<Boolean> deepDarkEscape;
    public final Setting<Boolean> pickupDrops;
    public final Setting<Boolean> autoTrash;
    public final Setting<List<Item>> trashItems;
    public final Setting<Double> interactRange;

    // ==================== 存储 ====================

    public final Setting<Boolean> useEnderChest;
    public final Setting<Integer> actionDelay;
    public final Setting<Integer> pickupTimeout;

    // ==================== 其他 ====================

    public final Setting<Integer> trashInterval;
    public final Setting<Boolean> setupBaritone;
    public final Setting<Boolean> baritoneScan;
    public final Setting<Integer> restartTimeout;
    public final Setting<Boolean> debugOutput;

    public AutoMineConfig(Settings settings) {
        sgGeneral = settings.getDefaultGroup();
        sgStore = settings.createGroup("存储");
        sgMisc = settings.createGroup("其他");

        mode = sgGeneral.add(new EnumSetting.Builder<MiningMode>()
                .name("挖矿模式")
                .description("钻石（主世界）或远古残骸（下界）")
                .defaultValue(MiningMode.DIAMOND)
                .build()
        );

        debrisYRange = sgGeneral.add(new BoolSetting.Builder()
                .name("残骸Y范围限制")
                .description("残骸模式限定 Y 8~22；关闭则只限制最低 Y=6 防挖穿基岩")
                .defaultValue(true)
                .build()
        );

        autoCompress = sgGeneral.add(new BoolSetting.Builder()
                .name("自动压块")
                .description("钻石模式下把 9 个钻石压成钻石块再存储，节省空间")
                .defaultValue(true)
                .build()
        );

        autoStore = sgGeneral.add(new BoolSetting.Builder()
                .name("背包满自动存储")
                .description("主背包满后自动找位置放潜影盒/末影箱存储")
                .defaultValue(true)
                .build()
        );

        pickaxeThreshold = sgGeneral.add(new IntSetting.Builder()
                .name("镐子耐久阈值")
                .description("镐子剩余耐久低于该值时用附魔之瓶修复")
                .defaultValue(200)
                .min(50)
                .sliderMax(500)
                .build()
        );

        autoRepair = sgGeneral.add(new BoolSetting.Builder()
                .name("自动修镐")
                .description("耐久不足时从末影箱取附魔之瓶盒子，用经验修补修复镐子")
                .defaultValue(true)
                .build()
        );

        deepDarkEscape = sgGeneral.add(new BoolSetting.Builder()
                .name("深暗之域逃离")
                .description("钻石模式检测到监守者区域（幽匿方块聚集）时逃离")
                .defaultValue(true)
                .build()
        );

        pickupDrops = sgGeneral.add(new BoolSetting.Builder()
                .name("拾取掉落物")
                .description("挖掉潜影盒/工作台/末影箱后用 Baritone 拾取")
                .defaultValue(true)
                .build()
        );

        autoTrash = sgGeneral.add(new BoolSetting.Builder()
                .name("自动扔垃圾")
                .description("按下方垃圾列表自动丢弃物品")
                .defaultValue(true)
                .build()
        );

        trashItems = sgGeneral.add(new ItemListSetting.Builder()
                .name("垃圾列表")
                .description("列表中的物品会被当作垃圾自动丢弃（选中即视为垃圾）")
                .defaultValue(
                        Items.COBBLESTONE, Items.DEEPSLATE, Items.COBBLED_DEEPSLATE, Items.TUFF,
                        Items.GRAVEL, Items.DIRT, Items.ANDESITE, Items.DIORITE, Items.GRANITE,
                        Items.NETHERRACK, Items.BASALT, Items.BLACKSTONE, Items.SOUL_SAND, Items.SOUL_SOIL,
                        Items.MAGMA_BLOCK, Items.CALCITE, Items.SMOOTH_BASALT, Items.DRIPSTONE_BLOCK,
                        Items.POINTED_DRIPSTONE
                )
                .build()
        );

        interactRange = sgGeneral.add(new DoubleSetting.Builder()
                .name("交互距离")
                .description("放置/打开/挖掘时允许的最大距离（格）")
                .defaultValue(4.0)
                .min(1.0)
                .max(6.0)
                .sliderMax(6.0)
                .build()
        );

        useEnderChest = sgStore.add(new BoolSetting.Builder()
                .name("末影箱补盒")
                .description("没有空潜影盒时，放末影箱换一个空盒")
                .defaultValue(true)
                .build()
        );

        actionDelay = sgStore.add(new IntSetting.Builder()
                .name("操作间隔")
                .description("容器内每次点击之间的等待 tick")
                .defaultValue(2)
                .min(1)
                .sliderMax(10)
                .build()
        );

        pickupTimeout = sgStore.add(new IntSetting.Builder()
                .name("拾取超时(tick)")
                .description("Baritone #pickup 多少 tick 没捡到就重发")
                .defaultValue(100)
                .min(20)
                .sliderMax(400)
                .build()
        );

        trashInterval = sgMisc.add(new IntSetting.Builder()
                .name("丢垃圾间隔(tick)")
                .defaultValue(20)
                .min(1)
                .sliderMax(60)
                .build()
        );

        setupBaritone = sgMisc.add(new BoolSetting.Builder()
                .name("设置Baritone参数")
                .description("自动下发 #set（Y范围 / 避让 / 掉落物扫描），停用时恢复")
                .defaultValue(true)
                .build()
        );

        baritoneScan = sgMisc.add(new BoolSetting.Builder()
                .name("Baritone扫描掉落物")
                .description("对应 mineScanDroppedItems，挖矿时把掉落物当目标")
                .defaultValue(true)
                .build()
        );

        restartTimeout = sgMisc.add(new IntSetting.Builder()
                .name("挖矿重启超时(tick)")
                .description("背包长时间无变化时重发 #mine（兜底 Baritone 卡住）")
                .defaultValue(600)
                .min(100)
                .sliderMax(2400)
                .build()
        );

        debugOutput = sgMisc.add(new BoolSetting.Builder()
                .name("调试输出")
                .description("在聊天栏输出详细状态")
                .defaultValue(false)
                .build()
        );
    }

    public enum MiningMode {
        DIAMOND("钻石（主世界）"),
        DEBRIS("远古残骸（下界）");

        private final String label;

        MiningMode(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }
}
