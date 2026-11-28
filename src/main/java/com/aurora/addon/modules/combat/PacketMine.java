package com.aurora.addon.modules.combat;

import com.aurora.addon.Aurora;
import com.aurora.addon.mixin.ClientWorldAccessor;
import it.unimi.dsi.fastutil.objects.Object2IntArrayMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntMaps;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.entity.player.StartBreakingBlockEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.renderer.text.TextRenderer;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.NametagUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.PendingUpdateManager;
import net.minecraft.client.network.SequencedPacketCreator;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.HandSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.*;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.util.shape.VoxelShapes;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TimerTask;

import static meteordevelopment.meteorclient.MeteorClient.mc;

public class PacketMine extends Module {
    public static PacketMine INSTANCE;

    public PacketMine() {
        super(Aurora.CATEGORYCOMBAT, "包挖掘", "发包挖掘，移植自LeavesHack");
        INSTANCE = this;
        // 确保 InventoryUtil 实例被创建以订阅 PacketEvent
        InventoryUtil.INSTANCE.hashCode();
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgGlass = settings.createGroup("自动玻璃");
    private final SettingGroup sgRender = settings.createGroup("渲染");

    private final Setting<Boolean> usingPause = sgGeneral.add(new BoolSetting.Builder()
            .name("使用暂停")
            .description("使用暂停")
            .defaultValue(true)
            .build()
    );
    private final Setting<Boolean> onlyMain = sgGeneral.add(new BoolSetting.Builder()
            .name("仅检查主手")
            .description("仅检查主手")
            .defaultValue(true)
            .visible(usingPause::get)
            .build()
    );
    public final Setting<InventoryUtil.MineSwitchMode> autoSwitch = sgGeneral.add(new EnumSetting.Builder<InventoryUtil.MineSwitchMode>()
            .name("自动切镐")
            .description("自动切镐")
            .defaultValue(InventoryUtil.MineSwitchMode.Silent)
            .build()
    );
    public final Setting<Integer> range = sgGeneral.add(new IntSetting.Builder()
            .name("操作距离")
            .description("操作距离")
            .defaultValue(6)
            .min(0)
            .sliderMax(12)
            .build()
    );
    public final Setting<Integer> maxBreaks = sgGeneral.add(new IntSetting.Builder()
            .name("最大尝试挖掘次数")
            .description("最大尝试挖掘次数")
            .defaultValue(6)
            .min(0)
            .sliderMax(10)
            .build()
    );
    private final Setting<Boolean> farCancel = sgGeneral.add(new BoolSetting.Builder()
            .name("过远取消")
            .description("过远取消")
            .defaultValue(true)
            .build()
    );
    private final Setting<Boolean> swing = sgGeneral.add(new BoolSetting.Builder()
            .name("挥手")
            .description("挥手")
            .defaultValue(true)
            .build()
    );
    private final Setting<Boolean> instantMine = sgGeneral.add(new BoolSetting.Builder()
            .name("秒挖")
            .description("秒挖")
            .defaultValue(false)
            .build()
    );
    private final Setting<Integer> instantDelay = sgGeneral.add(new IntSetting.Builder()
            .name("秒挖延迟")
            .description("秒挖延迟")
            .defaultValue(10)
            .min(0)
            .sliderMax(1000)
            .build()
    );
    private final Setting<Boolean> fastBypass = sgGeneral.add(new BoolSetting.Builder()
            .name("快速挖掘绕过")
            .description("快速挖掘绕过")
            .defaultValue(true)
            .build()
    );
    private final Setting<Boolean> doubleBreak = sgGeneral.add(new BoolSetting.Builder()
            .name("双挖")
            .description("双挖")
            .defaultValue(false)
            .build()
    );
    private final Setting<Boolean> checkGround = sgGeneral.add(new BoolSetting.Builder()
            .name("检查是否在地面上")
            .description("检查是否在地面上")
            .defaultValue(true)
            .build()
    );
    private final Setting<Boolean> bypassGround = sgGeneral.add(new BoolSetting.Builder()
            .name("滞空挖掘绕过")
            .description("滞空挖掘绕过")
            .defaultValue(false)
            .build()
    );
    private final Setting<Integer> switchDamage = sgGeneral.add(new IntSetting.Builder()
            .name("自动切镐挖掘进度阈值")
            .description("自动切镐挖掘进度阈值")
            .defaultValue(95)
            .min(0)
            .sliderMax(100)
            .build()
    );
    private final Setting<Integer> switchTime = sgGeneral.add(new IntSetting.Builder()
            .name("持镐时间")
            .description("持镐时间")
            .defaultValue(100)
            .min(0)
            .sliderMax(1000)
            .build()
    );
    public final Setting<Integer> mineDelay = sgGeneral.add(new IntSetting.Builder()
            .name("挖掘选择延迟")
            .description("挖掘选择延迟")
            .defaultValue(300)
            .min(0)
            .sliderMax(1000)
            .build()
    );
    private final Setting<Integer> packetDelay = sgGeneral.add(new IntSetting.Builder()
            .name("绕过包发送延迟")
            .description("绕过包发送延迟")
            .defaultValue(0)
            .min(0)
            .sliderMax(1000)
            .build()
    );
    private final Setting<Double> mineDamage = sgGeneral.add(new DoubleSetting.Builder()
            .name("总挖掘进度设置")
            .description("总挖掘进度设置")
            .defaultValue(0.8)
            .sliderMax(2.0)
            .build()
    );
    private final Setting<Double> animationExp = sgRender.add(new DoubleSetting.Builder()
            .name("动画指数")
            .defaultValue(3)
            .range(0, 10)
            .sliderRange(0, 10)
            .build()
    );
    private final Setting<Boolean> renderProgress = sgRender.add(new BoolSetting.Builder()
            .name("渲染进度")
            .description("渲染进度")
            .defaultValue(true)
            .build()
    );
    private final Setting<SettingColor> targetColor = sgRender.add(new ColorSetting.Builder()
            .name("主挖文本颜色")
            .description("主挖文本颜色")
            .defaultValue(new SettingColor(140, 142, 255, 255))
            .build()
    );
    private final Setting<SettingColor> secondColor = sgRender.add(new ColorSetting.Builder()
            .name("副挖文本颜色")
            .description("副挖文本颜色")
            .defaultValue(new SettingColor(140, 142, 255, 255))
            .build()
    );
    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
            .name("形状模式")
            .defaultValue(ShapeMode.Both)
            .build()
    );
    private final Setting<SettingColor> sideStartColor = sgRender.add(new ColorSetting.Builder()
            .name("侧面起始")
            .defaultValue(new SettingColor(140, 142, 255, 50))
            .build()
    );
    private final Setting<SettingColor> sideEndColor = sgRender.add(new ColorSetting.Builder()
            .name("侧面结束")
            .defaultValue(new SettingColor(140, 142, 255, 50))
            .build()
    );
    private final Setting<SettingColor> lineStartColor = sgRender.add(new ColorSetting.Builder()
            .name("线条起始")
            .defaultValue(new SettingColor(140, 142, 255, 255))
            .build()
    );
    private final Setting<SettingColor> lineEndColor = sgRender.add(new ColorSetting.Builder()
            .name("线条结束")
            .defaultValue(new SettingColor(140, 142, 255, 255))
            .build()
    );
    private final Setting<SettingColor> secondSideStartColor = sgRender.add(new ColorSetting.Builder()
            .name("副挖侧面起始")
            .defaultValue(new SettingColor(140, 142, 255, 50))
            .build()
    );
    private final Setting<SettingColor> secondSideEndColor = sgRender.add(new ColorSetting.Builder()
            .name("副挖侧面结束")
            .defaultValue(new SettingColor(140, 142, 255, 50))
            .build()
    );
    private final Setting<SettingColor> secondLineStartColor = sgRender.add(new ColorSetting.Builder()
            .name("副挖线条起始")
            .defaultValue(new SettingColor(140, 142, 255, 255))
            .build()
    );
    private final Setting<SettingColor> secondLineEndColor = sgRender.add(new ColorSetting.Builder()
            .name("副挖线条结束")
            .defaultValue(new SettingColor(140, 142, 255, 255))
            .build()
    );

    public static BlockPos selfClickPos = null;
    public static int maxBreaksCount;
    public static int publicProgress = 0, secondPublicProgress = 0;
    public static boolean completed = false;
    public static BlockPos targetPos, secondPos;
    private static float progress, secondProgress;
    private long lastTime, secondLastTime;
    private static boolean started, secondStarted;
    private double render = 1, secondRender = 1;
    private int oldSlot = -1;
    private final Timer bypassTimer = new Timer();
    private final Timer timer = new Timer();
    private final Timer secondTimer = new Timer();
    public final Timer mineTimer = new Timer();
    private final Timer instantTimer = new Timer();
    private boolean hasSwitch = false, secondHasSwitch = false;

    @Override
    public void onActivate() {
        reset();
    }

    @Override
    public void onDeactivate() {
        if (hasSwitch) {
            InventoryUtil.switchToSlot(oldSlot);
            hasSwitch = false;
        }
        if (secondHasSwitch) {
            InventoryUtil.switchToSlot(oldSlot);
            secondHasSwitch = false;
        }
    }

    @EventHandler
    public void onBreak(PacketEvent.Send event) {
        if (event.packet instanceof PlayerActionC2SPacket packet) {
            if (packet.getAction() == PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK) mineTimer.reset();
        }
    }

    @EventHandler
    private void onStartBreakingBlock(StartBreakingBlockEvent event) {
        if (!BlockUtils.canBreak(event.blockPos)) return;
        event.cancel();
        if (mineDelay.get() > 0 && !mineTimer.passedMs(mineDelay.get()) && completed) {
            targetPos = null;
            publicProgress = 0;
            started = false;
            progress = 0;
            completed = false;
            return;
        }
        if (!mineTimer.passedMs(mineDelay.get())) return;
        selfClickPos = event.blockPos;
        mine(event.blockPos);
    }

    public void mine(BlockPos pos) {
        mineTimer.reset();
        maxBreaksCount = 0;
        if (doubleBreak.get()) {
            if (targetPos != null && secondPos == null && !targetPos.equals(pos)) {
                if (completed) {
                    targetPos = pos;
                    secondStarted = false;
                    secondProgress = 0;
                    secondPublicProgress = 0;
                    publicProgress = 0;
                    started = false;
                    progress = 0;
                    completed = false;
                } else {
                    secondPos = targetPos;
                    targetPos = pos;
                    secondStarted = false;
                    secondProgress = 0;
                    secondPublicProgress = 0;
                    started = false;
                }
            } else if (targetPos == null || !targetPos.equals(pos)) {
                publicProgress = 0;
                targetPos = pos;
                started = false;
                progress = 0;
                completed = false;
            }
        } else {
            if (!pos.equals(targetPos)) {
                publicProgress = 0;
                targetPos = pos;
                started = false;
                progress = 0;
                completed = false;
            }
        }
        mineTimer.reset();
    }

    @Override
    public String getInfoString() {
        if (mc.player == null || mc.world == null) return null;
        if (targetPos == null) return null;
        double max = getMineTicks(getTool(targetPos));
        if (progress >= max * mineDamage.get()) return "[100%]";
        return "[" + publicProgress + "%]";
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        renderProgressText();
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.world == null || mc.player == null) return;
        renderProgressText();
        if ((targetPos == null || completed) && secondPos == null) selfClickPos = null;
        if (publicProgress >= 100) {
            if (!instantMine.get()) targetPos = null;
        }
        if (secondPublicProgress >= 100) {
            secondPos = null;
        }
        if (timer.passedMs(switchTime.get()) && hasSwitch && autoSwitch.get() != InventoryUtil.MineSwitchMode.None) {
            if (autoSwitch.get() == InventoryUtil.MineSwitchMode.Delay) InventoryUtil.switchToSlot(oldSlot);
            if (autoSwitch.get() == InventoryUtil.MineSwitchMode.Silent) InventoryUtil.sendPacket(new UpdateSelectedSlotC2SPacket(oldSlot));
            hasSwitch = false;
        }
        if (maxBreaksCount >= maxBreaks.get() * 10) {
            maxBreaksCount = 0;
            targetPos = null;
            secondPos = null;
        }
        if (secondPos != null && doubleBreak.get()) {
            if (farCancel.get() && Math.sqrt(mc.player.getEyePos().squaredDistanceTo(secondPos.toCenterPos())) > range.get()) {
                secondPos = null;
                return;
            }
            double secondMax = getMineTicks2(getTool(secondPos));
            double secondDelta = (System.currentTimeMillis() - secondLastTime) / 1000d;
            secondPublicProgress = (int) (secondProgress / (secondMax * mineDamage.get()) * 100);
            secondLastTime = System.currentTimeMillis();
            if (!secondStarted) {
                sendStart(secondPos);
                secondStarted = true;
                secondProgress = 0;
                return;
            }
            Double secondDamage = mineDamage.get();
            if (!checkGround.get() || mc.player.isOnGround()) {
                secondProgress += secondDelta * 20;
            } else if (checkGround.get() && !mc.player.isOnGround()) {
                secondProgress += secondDelta * 4;
            }
            renderSecondAnimation(event, secondDelta, secondDamage);
            if (secondProgress >= secondMax * secondDamage) {
                countMaxBreaks(secondPos);
                sendStopSecond();
            }
        }
        if (doubleBreak.get()) {
            if (!usingPause.get() || !checkPause(onlyMain.get())) {
                if ((secondPublicProgress >= switchDamage.get() || publicProgress >= switchDamage.get()) && !hasSwitch && secondPos != null) {
                    int bestSlot = getTool(secondPos);
                    if (!hasSwitch) oldSlot = mc.player.getInventory().getSelectedSlot();
                    if (autoSwitch.get() != InventoryUtil.MineSwitchMode.None && bestSlot != -1) {
                        if (autoSwitch.get() == InventoryUtil.MineSwitchMode.Delay) InventoryUtil.switchToSlot(bestSlot);
                        if (autoSwitch.get() == InventoryUtil.MineSwitchMode.Silent) InventoryUtil.sendPacket(new UpdateSelectedSlotC2SPacket(bestSlot));
                        timer.reset();
                        hasSwitch = true;
                    }
                }
            }
        }
        if (targetPos != null) {
            if (farCancel.get() && Math.sqrt(mc.player.getEyePos().squaredDistanceTo(targetPos.toCenterPos())) > range.get()) {
                targetPos = null;
                return;
            }
            double max = getMineTicks(getTool(targetPos));
            publicProgress = (int) (progress / (max * mineDamage.get()) * 100);
            if (progress >= max * mineDamage.get() && completed) {
                countMaxBreaks(targetPos);
            }
            if (instantMine.get() && completed) {
                Color side = getColor(sideStartColor.get(), sideEndColor.get(), 1);
                Color line = getColor(lineStartColor.get(), lineEndColor.get(), 1);
                event.renderer.box(new Box(targetPos), side, line, shapeMode.get(), 0);
                if (!mc.world.isAir(targetPos) && !mc.world.getBlockState(targetPos).isReplaceable() && instantTimer.passedMs(instantDelay.get())) {
                    sendStop();
                    instantTimer.reset();
                }
                return;
            }
            double delta = (System.currentTimeMillis() - lastTime) / 1000d;
            lastTime = System.currentTimeMillis();
            if (!started) {
                sendStart(targetPos);
                return;
            }
            Double damage = mineDamage.get();
            if (!checkGround.get() || mc.player.isOnGround()) {
                progress += delta * 20;
            } else if (checkGround.get() && !mc.player.isOnGround()) {
                progress += delta * 4;
            }
            renderAnimation(event, delta, damage);
            if (progress >= max * damage) {
                if (!instantMine.get()) sendStop();
                completed = true;
                if (!instantMine.get() && secondPos == null) targetPos = null;
            }
        }
    }

    private void countMaxBreaks(BlockPos pos) {
        if (isAir(pos) || mc.world.getBlockState(pos).isReplaceable()) {
            maxBreaksCount = 0;
            return;
        }
        if (usingPause.get() && checkPause(onlyMain.get())) return;
        maxBreaksCount++;
    }

    private void sendStart(BlockPos pos) {
        sendSequencedPacket(id -> new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.START_DESTROY_BLOCK, pos, BlockUtil.getClickSide(pos), id));
        if (fastBypass.get()) {
            BlockPos bypassPos = new BlockPosX(0, -999, 0);
            sendSequencedPacket(id -> new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.START_DESTROY_BLOCK, bypassPos, Direction.UP, id));
        }
        if (doubleBreak.get()) {
            long delay = packetDelay.get();
            java.util.Timer timer = new java.util.Timer();
            timer.schedule(new TimerTask() {
                @Override
                public void run() {
                    mc.execute(() -> {
                        sendSequencedPacket(id -> new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK, pos, BlockUtil.getClickSide(pos), id));
                    });
                    timer.cancel();
                }
            }, delay);
        }
        mc.player.swingHand(Hand.MAIN_HAND);
        if (pos.equals(targetPos)) {
            started = true;
            progress = 0;
        } else {
            secondStarted = true;
            secondProgress = 0;
        }
    }

    private void sendStop() {
        if (usingPause.get() && checkPause(onlyMain.get())) {
            return;
        }
        int bestSlot = getTool(targetPos);
        if (!doubleBreak.get() || secondPos == null) {
            if (!hasSwitch) oldSlot = mc.player.getInventory().getSelectedSlot();
            if (autoSwitch.get() != InventoryUtil.MineSwitchMode.None && bestSlot != -1) {
                if (autoSwitch.get() == InventoryUtil.MineSwitchMode.Delay) InventoryUtil.switchToSlot(bestSlot);
                if (autoSwitch.get() == InventoryUtil.MineSwitchMode.Silent) InventoryUtil.sendPacket(new UpdateSelectedSlotC2SPacket(bestSlot));
                timer.reset();
                hasSwitch = true;
            }
        }
        if (bypassGround.get() && !mc.player.isGliding() && targetPos != null && !isAir(targetPos) && !mc.player.isOnGround()) {
            mc.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.Full(mc.player.getX(), mc.player.getY() + 1.0e-9, mc.player.getZ(), mc.player.getYaw(), mc.player.getPitch(), true, mc.player.horizontalCollision));
            mc.player.onLanding();
        }
        if (swing.get()) attackSwingHand();
        sendSequencedPacket(id -> new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK, targetPos, BlockUtil.getClickSide(targetPos), id));
    }

    private void sendStopSecond() {
        if (bypassGround.get() && !mc.player.isGliding() && secondPos != null && !isAir(secondPos) && !mc.player.isOnGround()) {
            mc.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.Full(mc.player.getX(), mc.player.getY() + 1.0e-9, mc.player.getZ(), mc.player.getYaw(), mc.player.getPitch(), true, mc.player.horizontalCollision));
            mc.player.onLanding();
        }
    }

    private void attackSwingHand() {
        // 原 GlobalSetting 默认值: attackSwing=Packet, handMode=MainHand
        mc.getNetworkHandler().sendPacket(new HandSwingC2SPacket(Hand.MAIN_HAND));
    }

    private boolean isAir(BlockPos breakPos) {
        return mc.world.isAir(breakPos) || BlockUtil.getBlock(breakPos) == Blocks.FIRE && BlockUtil.hasCrystal(breakPos);
    }

    private float getMineTicks(int slot) {
        if (targetPos == null || mc.world == null || mc.player == null) return 20;
        BlockState state = mc.world.getBlockState(targetPos);
        float hardness = state.getHardness(mc.world, targetPos);
        if (hardness < 0) return Float.MAX_VALUE;
        if (hardness == 0) return 1;
        ItemStack stack = slot == -1
                ? ItemStack.EMPTY
                : mc.player.getInventory().getStack(slot);
        boolean canHarvest = stack.isSuitableFor(state);
        float speed = stack.getMiningSpeedMultiplier(state);
        int efficiency = InventoryUtil.getEnchantmentLevel(stack, Enchantments.EFFICIENCY);
        if (efficiency > 0 && speed > 1.0f) {
            speed += efficiency * efficiency + 1;
        }
        if (mc.player.hasStatusEffect(StatusEffects.HASTE)) {
            int amp = mc.player.getStatusEffect(StatusEffects.HASTE).getAmplifier();
            speed *= 1.0f + (amp + 1) * 0.2f;
        }
        if (mc.player.hasStatusEffect(StatusEffects.MINING_FATIGUE)) {
            int amp = mc.player.getStatusEffect(StatusEffects.MINING_FATIGUE).getAmplifier();
            speed *= switch (amp) {
                case 0 -> 0.3f;
                case 1 -> 0.09f;
                case 2 -> 0.0027f;
                default -> 0.00081f;
            };
        }
        float damage = speed / hardness / (canHarvest ? 30f : 100f);
        if (damage <= 0) return Float.MAX_VALUE;
        return 1f / damage;
    }

    private float getMineTicks2(int slot) {
        if (secondPos == null || mc.world == null || mc.player == null) return 20;
        BlockState state = mc.world.getBlockState(secondPos);
        float hardness = state.getHardness(mc.world, secondPos);
        if (hardness < 0) return Float.MAX_VALUE;
        if (hardness == 0) return 1;
        ItemStack stack = slot == -1
                ? ItemStack.EMPTY
                : mc.player.getInventory().getStack(slot);
        boolean canHarvest = stack.isSuitableFor(state);
        float speed = stack.getMiningSpeedMultiplier(state);
        int efficiency = InventoryUtil.getEnchantmentLevel(stack, Enchantments.EFFICIENCY);
        if (efficiency > 0 && speed > 1.0f) {
            speed += efficiency * efficiency + 1;
        }
        if (mc.player.hasStatusEffect(StatusEffects.HASTE)) {
            int amp = mc.player.getStatusEffect(StatusEffects.HASTE).getAmplifier();
            speed *= 1.0f + (amp + 1) * 0.2f;
        }
        if (mc.player.hasStatusEffect(StatusEffects.MINING_FATIGUE)) {
            int amp = mc.player.getStatusEffect(StatusEffects.MINING_FATIGUE).getAmplifier();
            speed *= switch (amp) {
                case 0 -> 0.3f;
                case 1 -> 0.09f;
                case 2 -> 0.0027f;
                default -> 0.00081f;
            };
        }
        float damage = speed / hardness / (canHarvest ? 30f : 100f);
        if (damage <= 0) return Float.MAX_VALUE;
        return 1f / damage;
    }

    private void renderAnimation(Render3DEvent event, double delta, double damage) {
        render = MathHelper.clamp(render + delta * 2, -2, 2);
        double max = getMineTicks(getTool(targetPos));
        double p = 1 - MathHelper.clamp(progress / (max * damage), 0, 1);
        p = Math.pow(p, animationExp.get());
        p = 1 - p;
        double size = p / 2;
        Box box = new Box(
                targetPos.getX() + 0.5 - size,
                targetPos.getY() + 0.5 - size,
                targetPos.getZ() + 0.5 - size,
                targetPos.getX() + 0.5 + size,
                targetPos.getY() + 0.5 + size,
                targetPos.getZ() + 0.5 + size
        );

        Color side = getColor(sideStartColor.get(), sideEndColor.get(), p);
        Color line = getColor(lineStartColor.get(), lineEndColor.get(), p);
        event.renderer.box(box, side, line, shapeMode.get(), 0);
    }

    private void renderSecondAnimation(Render3DEvent event, double delta, double damage) {
        secondRender = MathHelper.clamp(secondRender + delta * 2, -2, 2);
        double max = getMineTicks2(getTool(secondPos));
        double p = 1 - MathHelper.clamp(secondProgress / (max * damage), 0, 1);
        p = Math.pow(p, animationExp.get());
        p = 1 - p;

        double size = p / 2;
        Box box = new Box(
                secondPos.getX() + 0.5 - size,
                secondPos.getY() + 0.5 - size,
                secondPos.getZ() + 0.5 - size,
                secondPos.getX() + 0.5 + size,
                secondPos.getY() + 0.5 + size,
                secondPos.getZ() + 0.5 + size
        );

        Color side = getColor(secondSideStartColor.get(), secondSideEndColor.get(), p);
        Color line = getColor(secondLineStartColor.get(), secondLineEndColor.get(), p);

        event.renderer.box(box, side, line, shapeMode.get(), 0);
    }

    private void renderProgressText() {
        if (!renderProgress.get()) return;
        TextRenderer textRenderer = TextRenderer.get();
        if (targetPos != null) {
            Vector3d pos = new Vector3d(
                    targetPos.getX() + 0.5,
                    targetPos.getY() + 0.5,
                    targetPos.getZ() + 0.5
            );
            if (NametagUtils.to2D(pos, 1.5, true)) {
                NametagUtils.begin(pos);
                textRenderer.begin(NametagUtils.scale, false, true);
                String text = completed ? "Done" : publicProgress + "%";
                double width = textRenderer.getWidth(text, true);
                double height = textRenderer.getHeight(true);
                textRenderer.render(
                        text,
                        -width / 2,
                        -height / 2,
                        targetColor.get(),
                        true
                );
                textRenderer.end();
                NametagUtils.end();
            }
        }
        if (secondPos != null) {
            Vector3d pos = new Vector3d(
                    secondPos.getX() + 0.5,
                    secondPos.getY() + 0.5,
                    secondPos.getZ() + 0.5
            );
            if (NametagUtils.to2D(pos, 1.5, true)) {
                NametagUtils.begin(pos);
                textRenderer.begin(NametagUtils.scale, false, true);
                String text = secondPublicProgress + "%";
                double width = textRenderer.getWidth(text, true);
                double height = textRenderer.getHeight(true);
                textRenderer.render(
                        text,
                        -width / 2,
                        -height / 2,
                        secondColor.get(),
                        true
                );
                textRenderer.end();
                NametagUtils.end();
            }
        }
    }

    private Color getColor(Color start, Color end, double progress) {
        return new Color(
                lerp(start.r, end.r, progress),
                lerp(start.g, end.g, progress),
                lerp(start.b, end.b, progress),
                lerp(start.a, end.a, progress)
        );
    }

    private int lerp(double start, double end, double d) {
        return (int) Math.round(start + (end - start) * d);
    }

    private int getTool(BlockPos pos) {
        int index = -1;
        float CurrentFastest = 1.0f;
        for (int i = 0; i < 9; ++i) {
            final ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack != ItemStack.EMPTY) {
                final float digSpeed = InventoryUtil.getEnchantmentLevel(stack, Enchantments.EFFICIENCY);
                final float destroySpeed = stack.getMiningSpeedMultiplier(mc.world.getBlockState(pos));
                if (digSpeed + destroySpeed > CurrentFastest) {
                    CurrentFastest = digSpeed + destroySpeed;
                    index = i;
                }
            }
        }
        return index;
    }

    public void sendSequencedPacket(SequencedPacketCreator packetCreator) {
        if (mc.getNetworkHandler() == null || mc.world == null) return;
        try (PendingUpdateManager pendingUpdateManager = ((ClientWorldAccessor) mc.world).invokeGetPendingUpdateManager().incrementSequence()) {
            int i = pendingUpdateManager.getSequence();
            mc.getNetworkHandler().sendPacket(packetCreator.predict(i));
        }
    }

    public boolean checkPause(boolean onlyMain) {
        return mc.options.useKey.isPressed() && (!onlyMain || mc.player.getActiveHand() == Hand.MAIN_HAND);
    }

    public void reset() {
        maxBreaksCount = 0;
        hasSwitch = false;
        secondHasSwitch = false;
        bypassTimer.setMs(999999);
        mineTimer.setMs(999999);
        instantTimer.setMs(999999);
        timer.setMs(999999);
        secondTimer.setMs(999999);
        targetPos = null;
        secondPos = null;
        started = false;
        secondStarted = false;
        publicProgress = 0;
        secondPublicProgress = 0;
        progress = 0;
        secondProgress = 0;
        lastTime = System.currentTimeMillis();
        secondLastTime = System.currentTimeMillis();
        render = 1;
    }

    // ======================= 内联依赖 =======================

    private static class Timer {
        private long time = -1L;

        public Timer() {
            reset();
        }

        public Timer reset() {
            time = System.nanoTime();
            return this;
        }

        public boolean passedMs(long ms) {
            return System.nanoTime() - time >= ms * 1000000L;
        }

        public boolean passedMs(double ms) {
            return passedMs((long) ms);
        }

        public void setMs(long ms) {
            time = System.nanoTime() - ms * 1000000L;
        }
    }

    private static class BlockPosX extends BlockPos {
        public BlockPosX(double x, double y, double z) {
            super(MathHelper.floor(x), MathHelper.floor(y), MathHelper.floor(z));
        }
    }

    private static class InventoryUtil {
        private static final MinecraftClient mc = MinecraftClient.getInstance();
        public static final InventoryUtil INSTANCE = new InventoryUtil();
        public static int serverSlot = 0;

        private InventoryUtil() {
            MeteorClient.EVENT_BUS.subscribe(this);
        }

        @EventHandler
        public void onPacketSend(PacketEvent.Send event) {
            if (event.packet instanceof UpdateSelectedSlotC2SPacket packet) {
                // 原 GlobalSetting 默认值: noBadPackets=true
                if (packet.getSelectedSlot() == serverSlot) {
                    event.cancel();
                }
                serverSlot = packet.getSelectedSlot();
            }
        }

        public static int getEnchantmentLevel(ItemStack itemStack, RegistryKey<Enchantment> enchantment) {
            if (itemStack.isEmpty()) return 0;
            Object2IntMap<RegistryEntry<Enchantment>> itemEnchantments = new Object2IntArrayMap<>();
            getEnchantments(itemStack, itemEnchantments);
            return getEnchantmentLevel(itemEnchantments, enchantment);
        }

        public static int getEnchantmentLevel(Object2IntMap<RegistryEntry<Enchantment>> itemEnchantments, RegistryKey<Enchantment> enchantment) {
            for (Object2IntMap.Entry<RegistryEntry<Enchantment>> entry : Object2IntMaps.fastIterable(itemEnchantments)) {
                if (entry.getKey().matchesKey(enchantment)) return entry.getIntValue();
            }
            return 0;
        }

        public static void getEnchantments(ItemStack itemStack, Object2IntMap<RegistryEntry<Enchantment>> enchantments) {
            enchantments.clear();
            if (!itemStack.isEmpty()) {
                Set<Object2IntMap.Entry<RegistryEntry<Enchantment>>> itemEnchantments = itemStack.getItem() == Items.ENCHANTED_BOOK
                        ? itemStack.getOrDefault(DataComponentTypes.STORED_ENCHANTMENTS, ItemEnchantmentsComponent.DEFAULT).getEnchantmentEntries()
                        : itemStack.getEnchantments().getEnchantmentEntries();
                for (Object2IntMap.Entry<RegistryEntry<Enchantment>> entry : itemEnchantments) {
                    enchantments.put(entry.getKey(), entry.getIntValue());
                }
            }
        }

        public static void switchToSlot(int slot) {
            // 原 GlobalSetting 默认值: clientSwitch=true
            mc.player.getInventory().setSelectedSlot(slot);
            sendPacket(new UpdateSelectedSlotC2SPacket(slot));
        }

        public static void sendPacket(Packet<?> packet) {
            mc.getNetworkHandler().sendPacket(packet);
        }

        public enum MineSwitchMode {
            Delay,
            Silent,
            None
        }
    }

    private static class BlockUtil {
        private static final MinecraftClient mc = MinecraftClient.getInstance();
        private static final double MIN_EYE_HEIGHT = 0.4;
        private static final double MAX_EYE_HEIGHT = 1.62;
        private static final double MOVEMENT_THRESHOLD = 0.0002;

        public static Block getBlock(BlockPos pos) {
            return mc.world.getBlockState(pos).getBlock();
        }

        public static boolean hasCrystal(BlockPos pos) {
            for (Entity entity : getEndCrystals(new Box(pos))) {
                if (!entity.isAlive() || !(entity instanceof EndCrystalEntity))
                    continue;
                return true;
            }
            return false;
        }

        public static List<EndCrystalEntity> getEndCrystals(Box box) {
            List<EndCrystalEntity> list = new ArrayList<>();
            for (Entity entity : mc.world.getEntities()) {
                if (entity instanceof EndCrystalEntity crystal) {
                    if (crystal.getBoundingBox().intersects(box)) {
                        list.add(crystal);
                    }
                }
            }
            return list;
        }

        public static Direction getClickSide(BlockPos pos) {
            Direction side = null;
            double range = 100;
            for (Direction i : Direction.values()) {
                if (!canSee(pos, i)) continue;
                if (MathHelper.sqrt((float) mc.player.getEyePos().squaredDistanceTo(pos.offset(i).toCenterPos())) > range)
                    continue;
                side = i;
                range = MathHelper.sqrt((float) mc.player.getEyePos().squaredDistanceTo(pos.offset(i).toCenterPos()));
            }
            if (side != null) return side;
            side = Direction.UP;
            for (Direction i : Direction.values()) {
                if (!isGrimDirection(pos, i)) continue;
                if (MathHelper.sqrt((float) mc.player.getEyePos().squaredDistanceTo(pos.offset(i).toCenterPos())) > range)
                    continue;
                side = i;
                range = MathHelper.sqrt((float) mc.player.getEyePos().squaredDistanceTo(pos.offset(i).toCenterPos()));
            }
            return side;
        }

        public static boolean canSee(BlockPos pos, Direction side) {
            Vec3d testVec = pos.toCenterPos().add(side.getVector().getX() * 0.5, side.getVector().getY() * 0.5, side.getVector().getZ() * 0.5);
            HitResult result = mc.world.raycast(new RaycastContext(mc.player.getEyePos(), testVec, RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player));
            return result == null || result.getType() == HitResult.Type.MISS;
        }

        private static Box getCombinedBox(BlockPos pos, World level) {
            VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos).offset(pos.getX(), pos.getY(), pos.getZ());
            Box combined = new Box(pos);
            for (Box box : shape.getBoundingBoxes()) {
                double minX = Math.max(box.minX, combined.minX);
                double minY = Math.max(box.minY, combined.minY);
                double minZ = Math.max(box.minZ, combined.minZ);
                double maxX = Math.min(box.maxX, combined.maxX);
                double maxY = Math.min(box.maxY, combined.maxY);
                double maxZ = Math.min(box.maxZ, combined.maxZ);
                combined = new Box(minX, minY, minZ, maxX, maxY, maxZ);
            }
            return combined;
        }

        private static boolean isIntersected(Box bb, Box other) {
            return other.maxX - VoxelShapes.MIN_SIZE > bb.minX
                    && other.minX + VoxelShapes.MIN_SIZE < bb.maxX
                    && other.maxY - VoxelShapes.MIN_SIZE > bb.minY
                    && other.minY + VoxelShapes.MIN_SIZE < bb.maxY
                    && other.maxZ - VoxelShapes.MIN_SIZE > bb.minZ
                    && other.minZ + VoxelShapes.MIN_SIZE < bb.maxZ;
        }

        public static boolean isGrimDirection(BlockPos pos, Direction direction) {
            Box combined = getCombinedBox(pos, mc.world);
            ClientPlayerEntity player = mc.player;
            Box eyePositions = new Box(player.getX(), player.getY() + MIN_EYE_HEIGHT, player.getZ(), player.getX(), player.getY() + MAX_EYE_HEIGHT, player.getZ()).expand(MOVEMENT_THRESHOLD);
            if (isIntersected(eyePositions, combined)) {
                return true;
            }
            return !switch (direction) {
                case NORTH -> eyePositions.minZ > combined.minZ;
                case SOUTH -> eyePositions.maxZ < combined.maxZ;
                case EAST -> eyePositions.maxX < combined.maxX;
                case WEST -> eyePositions.minX > combined.minX;
                case UP -> eyePositions.maxY < combined.maxY;
                case DOWN -> eyePositions.minY > combined.minY;
            };
        }
    }
}