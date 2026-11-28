package com.aurora.addon.modules.production.autoassemblebox;

import com.aurora.addon.modules.production.AutoAssembleBox;
import com.aurora.addon.modules.utils.MineSingleBlock;
import com.aurora.addon.modules.utils.WalkToPlace;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;

public class MineSlotShulkerResupply {
    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final AutoAssembleBox module;
    private final WalkToPlace walkToPlace = new WalkToPlace();

    private enum State {
        IDLE, GOTO_SLOT, ROTATE_MINE, MINE, WAIT_MINE, START_PICKUP, WAIT_PICKUP, NEXT_SLOT,
        GOTO_INPUT, ROTATE_INPUT, OPEN_INPUT, DEPOSIT, CLOSE_INPUT, DONE
    }

    private State state = State.IDLE;
    private BlockPos origin;
    private BlockPos inputChestPos;
    private final Map<Integer, BlockPos> slotSigns = new HashMap<>();

    private int currentSlotIndex = 1;
    private int stepTimer = 0;
    private int pickupTimer = 0;
    private int preBoxCount = 0;
    private boolean running = false;

    public MineSlotShulkerResupply(AutoAssembleBox module) {
        this.module = module;
    }

    public void start(BlockPos origin, BlockPos inputChestPos, Map<Integer, BlockPos> slotSigns) {
        this.origin = origin;
        this.inputChestPos = inputChestPos;
        this.slotSigns.clear();
        this.slotSigns.putAll(slotSigns);

        this.running = true;
        this.state = State.GOTO_SLOT;
        this.currentSlotIndex = 1;
        this.stepTimer = 0;
        this.pickupTimer = 0;
        module.info("开始挖取 1-27 槽位潜影盒进行补给...");
    }

    public void stop() {
        running = false;
        state = State.IDLE;
        walkToPlace.stop();
        MineSingleBlock.INSTANCE.stop();
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendChatMessage("#stop");
        }
        if (mc.currentScreen != null) {
            mc.player.closeHandledScreen();
        }
    }

    public boolean isRunning() {
        return running;
    }

    public void tick() {
        if (!running || mc.player == null || mc.world == null) return;
        if (stepTimer > 0) { stepTimer--; return; }

        switch (state) {
            case GOTO_SLOT -> goToSlot();
            case ROTATE_MINE -> rotateMine();
            case MINE -> mine();
            case WAIT_MINE -> waitMine();
            case START_PICKUP -> startPickup();
            case WAIT_PICKUP -> waitPickup();
            case NEXT_SLOT -> nextSlot();
            case GOTO_INPUT -> goToInput();
            case ROTATE_INPUT -> rotateInput();
            case OPEN_INPUT -> openInput();
            case DEPOSIT -> deposit();
            case CLOSE_INPUT -> closeInput();
            case DONE -> finish();
        }
    }

    // ==================== 挖盒阶段 ====================
    private void goToSlot() {
        walkToPlace.setTarget(getSlotWalkPos(currentSlotIndex));
        state = State.ROTATE_MINE;
    }

    private void rotateMine() {
        if (!walkToPlace.isFinished()) {
            walkToPlace.tick();
            return;
        }
        BlockPos shulkerPos = getSlotShulkerPos(currentSlotIndex);
        Direction face = getInwardFace(currentSlotIndex);
        lookAt(shulkerPos, face);
        stepTimer = 5;
        state = State.MINE;
    }

    private void mine() {
        BlockPos shulkerPos = getSlotShulkerPos(currentSlotIndex);
        if (shulkerPos == null || mc.world.isAir(shulkerPos)) {
            module.info("Slot %d 没有潜影盒，跳过。", currentSlotIndex);
            state = State.NEXT_SLOT;
            return;
        }

        preBoxCount = countShulkerBoxes();
        MineSingleBlock.INSTANCE.stop();
        MineSingleBlock.INSTANCE.mine(shulkerPos);
        state = State.WAIT_MINE;
    }

    private void waitMine() {
        // 挖掘过程中如果入包了，直接去下一个
        if (countShulkerBoxes() > preBoxCount) {
            module.info("Slot %d 盒子已直接吸附", currentSlotIndex);
            state = State.NEXT_SLOT;
            return;
        }

        if (MineSingleBlock.targetPos == null) {
            state = State.START_PICKUP;
            stepTimer = 10; // 等待掉落物生成
        }
    }

    private void startPickup() {
        if (countShulkerBoxes() > preBoxCount) {
            state = State.NEXT_SLOT;
            return;
        }

        walkToPlace.stop();
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendChatMessage("#pickup minecraft:shulker_box");
        }
        state = State.WAIT_PICKUP;
        pickupTimer = 100; // 5秒超时
    }

    private void waitPickup() {
        if (countShulkerBoxes() > preBoxCount) {
            if (mc.getNetworkHandler() != null) {
                mc.getNetworkHandler().sendChatMessage("#stop");
            }
            module.info("Slot %d 盒子拾取成功", currentSlotIndex);
            state = State.NEXT_SLOT;
        } else {
            if (pickupTimer > 0) {
                pickupTimer--;
            } else {
                module.warning("Slot %d 拾取超时，重发指令", currentSlotIndex);
                preBoxCount = countShulkerBoxes();
                if (mc.getNetworkHandler() != null) {
                    mc.getNetworkHandler().sendChatMessage("#pickup minecraft:shulker_box");
                }
                pickupTimer = 100;
            }
        }
    }

    private void nextSlot() {
        currentSlotIndex++;
        if (currentSlotIndex > 27) {
            module.info("所有槽位挖取完毕，前往输入箱储存...");
            state = State.GOTO_INPUT;
        } else {
            state = State.GOTO_SLOT;
        }
    }

    // ==================== 存入输入箱阶段 ====================
    private void goToInput() {
        Direction side = getSideDirection(inputChestPos);
        walkToPlace.setTarget(inputChestPos.offset(side));
        state = State.ROTATE_INPUT;
    }

    private void rotateInput() {
        if (!walkToPlace.isFinished()) {
            walkToPlace.tick();
            return;
        }
        lookAt(inputChestPos, getSideDirection(inputChestPos));
        stepTimer = 5;
        state = State.OPEN_INPUT;
    }

    private void openInput() {
        interactBlock(inputChestPos, getSideDirection(inputChestPos));
        stepTimer = 12;
        state = State.DEPOSIT;
    }

    private void deposit() {
        if (!(mc.player.currentScreenHandler instanceof GenericContainerScreenHandler)) {
            if (stepTimer > 0) return;
            module.error("补给存入失败：未能打开输入箱！");
            stop();
            return;
        }

        boolean moved = false;
        for (Slot slot : mc.player.currentScreenHandler.slots) {
            // 只操作玩家背包里的潜影盒
            if (slot.inventory == mc.player.getInventory()) {
                ItemStack stack = slot.getStack();
                if (stack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock) {
                    mc.interactionManager.clickSlot(mc.player.currentScreenHandler.syncId, slot.id, 0, SlotActionType.QUICK_MOVE, mc.player);
                    moved = true;
                    break; // 每次移动一个，等待 tick
                }
            }
        }

        if (!moved) {
            state = State.CLOSE_INPUT;
            stepTimer = 5;
        } else {
            stepTimer = 2; // 移动后稍作等待
        }
    }

    private void closeInput() {
        mc.player.closeHandledScreen();
        state = State.DONE;
        stepTimer = 5;
    }

    private void finish() {
        module.info("补给完成！重新启动装配流程...");
        stop();
        module.startAssembleAgain(); // 回调主模块重新开始装配
    }

    // ==================== 工具方法 ====================
    private int countShulkerBoxes() {
        int count = 0;
        if (mc.player == null) return 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isEmpty() && stack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private BlockPos getSlotShulkerPos(int n) {
        BlockPos signPos = slotSigns.get(n);
        if (signPos != null) return signPos.up();
        // 兜底
        if (n >= 1 && n <= 9) return origin.add(4 - (n - 1), 1, 5);
        else if (n >= 10 && n <= 18) return origin.add(-5, 1, 4 - (n - 10));
        else return origin.add(-4 + (n - 19), 1, -5);
    }

    private BlockPos getSlotWalkPos(int n) {
        if (n >= 1 && n <= 9) return origin.add(4 - (n - 1), 0, 4);
        else if (n >= 10 && n <= 18) return origin.add(-4, 0, 4 - (n - 10));
        else return origin.add(-4 + (n - 19), 0, -4);
    }

    private Direction getInwardFace(int n) {
        if (n >= 1 && n <= 9) return Direction.NORTH;
        else if (n >= 10 && n <= 18) return Direction.EAST;
        else return Direction.SOUTH;
    }

    private Direction getSideDirection(BlockPos chestPos) {
        if (mc.player == null) return Direction.UP;
        Vec3d eye = mc.player.getEyePos();
        Vec3d center = chestPos.toCenterPos();
        double dx = eye.x - center.x;
        double dz = eye.z - center.z;
        if (Math.abs(dx) > Math.abs(dz)) {
            return dx > 0 ? Direction.EAST : Direction.WEST;
        } else {
            return dz > 0 ? Direction.SOUTH : Direction.NORTH;
        }
    }

    private void lookAt(BlockPos pos, Direction face) {
        if (mc.player == null) return;
        Vec3d hitVec = new Vec3d(
                pos.getX() + 0.5 + face.getOffsetX() * 0.5,
                pos.getY() + 0.5 + face.getOffsetY() * 0.5,
                pos.getZ() + 0.5 + face.getOffsetZ() * 0.5
        );
        Vec3d eye = mc.player.getEyePos();
        double dx = hitVec.x - eye.x;
        double dy = hitVec.y - eye.y;
        double dz = hitVec.z - eye.z;
        double distXZ = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) (-Math.toDegrees(Math.atan2(dy, distXZ)));
        mc.player.setYaw(yaw);
        mc.player.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
    }

    private void interactBlock(BlockPos pos, Direction face) {
        if (mc.player == null || mc.interactionManager == null) return;
        Vec3d hitVec = new Vec3d(
                pos.getX() + 0.5 + face.getOffsetX() * 0.5,
                pos.getY() + 0.5 + face.getOffsetY() * 0.5,
                pos.getZ() + 0.5 + face.getOffsetZ() * 0.5
        );
        BlockHitResult hit = new BlockHitResult(hitVec, face, pos, false);
        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        mc.player.swingHand(Hand.MAIN_HAND);
    }
}