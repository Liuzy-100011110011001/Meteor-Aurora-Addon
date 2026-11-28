package com.aurora.addon.modules.production;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.production.autoassemblebox.AssembleBox;
import com.aurora.addon.modules.production.autoassemblebox.BuildPlatform;
import com.aurora.addon.modules.production.autoassemblebox.MineSlotShulkerResupply;
import meteordevelopment.meteorclient.events.game.OpenScreenEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;

import java.util.List;

public class AutoAssembleBox extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgItems   = settings.createGroup("物品需求");

    private final Setting<Double> interactDistance = sgGeneral.add(new DoubleSetting.Builder()
            .name("交互距离")
            .description("在多远的距离内停下并开始与箱子/方块交互")
            .defaultValue(3.0)
            .min(1.0)
            .sliderMax(6.0)
            .build()
    );

    private final Setting<List<Block>> targetBlocks = sgItems.add(new BlockListSetting.Builder()
            .name("指定方块")
            .defaultValue(Blocks.OAK_PLANKS)
            .build());

    private final Setting<Boolean> autoMineResupply = sgGeneral.add(new BoolSetting.Builder()
            .name("自动挖槽位补给")
            .description("当输入箱为空时，自动挖掉槽位上的潜影盒补给到输入箱")
            .defaultValue(false)
            .build()
    );

    private final Setting<Boolean> startBuildButton = sgGeneral.add(new BoolSetting.Builder()
            .name("开始搭建平台")
            .description("点击后开始自动搭建 27 个 Slot 以及输入输出箱")
            .defaultValue(false)
            .onChanged(this::onStartBuildButtonChanged)
            .build());

    private final Setting<Boolean> startAssembleButton = sgGeneral.add(new BoolSetting.Builder()
            .name("开始装配Kit")
            .description("寻找告示牌并开始装配 Kit")
            .defaultValue(false)
            .onChanged(this::onStartAssembleButtonChanged)
            .build());

    private final BuildPlatform buildPlatform;
    private final AssembleBox assembleBox;
    private final MineSlotShulkerResupply resupplyLogic;

    public AutoAssembleBox() {
        super(Aurora.CATEGORYPRODUCTION, "自动装配kit", "...");
        this.buildPlatform = new BuildPlatform(this, targetBlocks);
        this.assembleBox = new AssembleBox(this);
        this.resupplyLogic = new MineSlotShulkerResupply(this);
    }

    @Override
    public void onActivate() {
        buildPlatform.stop();
        assembleBox.stop();
        resupplyLogic.stop();
        if (startBuildButton.get()) startBuildButton.set(false);
        if (startAssembleButton.get()) startAssembleButton.set(false);
    }

    @Override
    public void onDeactivate() {
        buildPlatform.stop();
        assembleBox.stop();
        resupplyLogic.stop();
    }

    private void onStartBuildButtonChanged(boolean value) {
        if (!value) return;
        if (!isActive()) { resetBuildButton(); return; }
        buildPlatform.start();
        resetBuildButton();
    }

    private void onStartAssembleButtonChanged(boolean value) {
        if (!value) return;
        if (!isActive()) { resetAssembleButton(); return; }
        assembleBox.start();
        resetAssembleButton();
    }

    private void resetBuildButton() {
        if (startBuildButton.get()) startBuildButton.set(false);
    }

    private void resetAssembleButton() {
        if (startAssembleButton.get()) startAssembleButton.set(false);
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (!isActive()) return;
        if (buildPlatform.isRunning()) buildPlatform.tick();
        if (assembleBox.isRunning()) assembleBox.tick();
        if (resupplyLogic.isRunning()) resupplyLogic.tick();
    }

    @EventHandler
    private void onOpenScreen(OpenScreenEvent event) {
        if (!isActive()) return;
        if (buildPlatform.isRunning()) buildPlatform.onOpenScreen(event);
    }

    public double getInteractDistance() {
        return interactDistance.get();
    }

    public boolean isAutoMineResupply() {
        return autoMineResupply.get();
    }

    // 回调：当补给逻辑完成后，重新启动装配
    public void startAssembleAgain() {
        if (isActive()) {
            assembleBox.start();
        }
    }

    // 暴露给 AssembleBox 调用的启动补给方法
    public void startResupply(BlockPos origin, BlockPos inputChestPos, java.util.Map<Integer, BlockPos> slotSigns) {
        resupplyLogic.start(origin, inputChestPos, slotSigns);
    }
}