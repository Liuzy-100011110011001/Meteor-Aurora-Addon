package com.aurora.addon.modules.production.autoassemblebox;

import com.aurora.addon.modules.production.AutoAssembleBox;
import com.aurora.addon.modules.utils.MineSingleBlock;
import com.aurora.addon.modules.utils.WalkToPlace;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.ShulkerBoxScreenHandler;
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

public class AssembleBox {
    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final AutoAssembleBox module;
    private final WalkToPlace walkToPlace = new WalkToPlace();

    private enum State {
        IDLE, FIND_ORIGIN,
        GOTO_INPUT, ROTATE_INPUT, OPEN_INPUT, TAKE_SHULKER, CLOSE_INPUT,
        SLOT_START, GOTO_SLOT, ROTATE_SLOT, OPEN_SLOT, TAKE_ITEM, CLOSE_SLOT, SLOT_NEXT,
        GOTO_CENTER_PLACE, ROTATE_CENTER_PLACE, PLACE_CENTER_BOX,
        GOTO_CENTER_FILL, ROTATE_CENTER_FILL, OPEN_CENTER_FILL, FILL_CENTER, CLOSE_CENTER,
        ROTATE_CENTER_MINE, MINE_CENTER, WAIT_MINE, START_PICKUP, WAIT_PICKUP,
        GOTO_OUTPUT, ROTATE_OUTPUT, OPEN_OUTPUT, PUT_OUTPUT, CLOSE_OUTPUT, LOOP_BACK,
        DONE, ERROR
    }

    private State state = State.IDLE;
    private BlockPos origin;
    private BlockPos centerBoxPos;
    private BlockPos inputChestPos;
    private BlockPos outputChestPos;

    private int currentSlotIndex = 1; // 1 - 27
    private int stepTimer = 0;
    private int pickupTimer = 0;
    private int preBoxCount = 0;
    private boolean running = false;

    private final Map<Integer, BlockPos> slotSigns = new HashMap<>();

    public AssembleBox(AutoAssembleBox module) {
        this.module = module;
    }

    public void start() {
        if (mc.player == null || mc.world == null) return;
        if (running) {
            module.warning("装配逻辑正在运行中！");
            return;
        }
        running = true;
        state = State.FIND_ORIGIN;
        stepTimer = 0;
        pickupTimer = 0;
        slotSigns.clear();
        currentSlotIndex = 1;
        origin = null;
        inputChestPos = null;
        outputChestPos = null;
        module.info("开始装配 Kit 流水线...");
    }

    public void stop() {
        running = false;
        state = State.IDLE;
        walkToPlace.stop();
        MineSingleBlock.INSTANCE.stop();
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendChatMessage("#stop"); // 确保停止 Baritone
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

        if (stepTimer > 0) {
            stepTimer--;
            return;
        }

        switch (state) {
            case FIND_ORIGIN -> findOrigin();

            case GOTO_INPUT -> goToInput();
            case ROTATE_INPUT -> rotateInput();
            case OPEN_INPUT -> openInput();
            case TAKE_SHULKER -> takeShulker();
            case CLOSE_INPUT -> closeInput();

            case SLOT_START -> slotStart();
            case GOTO_SLOT -> goToSlot();
            case ROTATE_SLOT -> rotateSlot();
            case OPEN_SLOT -> openSlot();
            case TAKE_ITEM -> takeItem();
            case CLOSE_SLOT -> closeSlot();
            case SLOT_NEXT -> slotNext();

            case GOTO_CENTER_PLACE -> goToCenterPlace();
            case ROTATE_CENTER_PLACE -> rotateCenterPlace();
            case PLACE_CENTER_BOX -> placeCenterBox();

            case GOTO_CENTER_FILL -> goToCenterFill();
            case ROTATE_CENTER_FILL -> rotateCenterFill();
            case OPEN_CENTER_FILL -> openCenterFill();
            case FILL_CENTER -> fillCenter();
            case CLOSE_CENTER -> closeCenter();

            case ROTATE_CENTER_MINE -> rotateCenterMine();
            case MINE_CENTER -> mineCenter();
            case WAIT_MINE -> waitMine();
            case START_PICKUP -> startPickup();
            case WAIT_PICKUP -> waitPickup();

            case GOTO_OUTPUT -> goToOutput();
            case ROTATE_OUTPUT -> rotateOutput();
            case OPEN_OUTPUT -> openOutput();
            case PUT_OUTPUT -> putOutput();
            case CLOSE_OUTPUT -> closeOutput();
            case LOOP_BACK -> loopBack();

            case DONE -> finish();
            case ERROR -> stop();
        }
    }

    // ==================== 1. 寻找原点与箱子 ====================
    private void findOrigin() {
        BlockPos playerPos = mc.player.getBlockPos();
        slotSigns.clear();
        inputChestPos = null;
        outputChestPos = null;

        BlockPos min = playerPos.add(-16, -8, -16);
        BlockPos max = playerPos.add(16, 8, 16);

        for (BlockPos p : BlockPos.iterate(min, max)) {
            BlockEntity be = mc.world.getBlockEntity(p);
            if (be instanceof SignBlockEntity sign) {
                String line0 = sign.getText(true).getMessage(0, false).getString();
                if (line0 == null) continue;

                if (line0.startsWith("Slot ")) {
                    try {
                        int slotNum = Integer.parseInt(line0.replace("Slot ", "").trim());
                        if (slotNum >= 1 && slotNum <= 27) slotSigns.put(slotNum, p.toImmutable());
                    } catch (NumberFormatException ignored) {}
                } else if (line0.contains("空盒放置")) {
                    inputChestPos = p.down();
                } else if (line0.contains("kit输出")) {
                    outputChestPos = p.down();
                }
            }
        }

        if (inputChestPos != null) {
            origin = inputChestPos.south();
        } else if (outputChestPos != null) {
            origin = outputChestPos.north();
        } else if (slotSigns.containsKey(1)) {
            BlockPos s1 = slotSigns.get(1);
            origin = new BlockPos(s1.getX() - 4, s1.getY(), s1.getZ() - 5);
        }

        if (origin == null || slotSigns.isEmpty()) {
            module.error("未找到平台或箱子，请检查站位！");
            state = State.ERROR;
            return;
        }

        centerBoxPos = origin;
        module.info("原点推算成功: %s", origin.toShortString());
        state = State.GOTO_INPUT;
    }

    // ==================== 2. 拿空盒 ====================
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
        state = State.TAKE_SHULKER;
    }

    private void takeShulker() {
        if (!(mc.player.currentScreenHandler instanceof GenericContainerScreenHandler)) {
            if (stepTimer > 0) return;
            module.error("未能打开输入箱！");
            state = State.ERROR;
            return;
        }

        boolean found = false;
        for (Slot slot : mc.player.currentScreenHandler.slots) {
            if (slot.inventory == mc.player.getInventory()) continue;

            ItemStack stack = slot.getStack();
            if (stack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock) {
                mc.interactionManager.clickSlot(mc.player.currentScreenHandler.syncId, slot.id, 0, SlotActionType.QUICK_MOVE, mc.player);
                found = true;
                break;
            }
        }

        if (!found) {
            // ★ 增加判断：如果开启了自动补给
            if (module.isAutoMineResupply()) {
                module.info("输入箱里没有空盒了，启动自动挖槽位补给...");
                mc.player.closeHandledScreen();
                // 传递原点、输入箱坐标、告示牌信息给补给类
                module.startResupply(origin, inputChestPos, slotSigns);
                // 停止当前流水线
                this.stop();
            } else {
                module.info("输入箱里没有空盒了，全部装配结束！");
                state = State.DONE;
            }
            return;
        }

        state = State.CLOSE_INPUT;
        stepTimer = 6;
    }

    private void closeInput() {
        mc.player.closeHandledScreen();
        if (mc.player != null) {
            var inv = mc.player.getInventory();
            for (int i = 0; i < 9; i++) {
                ItemStack stack = inv.getStack(i);
                if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem)) {
                    inv.setSelectedSlot(i);
                    break;
                }
            }
        }

        currentSlotIndex = 1;
        state = State.SLOT_START;
    }

    // ==================== 3. 遍历槽位拿取物品 ====================
    private void slotStart() {
        if (currentSlotIndex > 27) {
            walkToPlace.setTarget(origin.add(-2, 0, 0));
            state = State.GOTO_CENTER_PLACE;
            return;
        }
        walkToPlace.setTarget(getSlotWalkPos(currentSlotIndex));
        state = State.GOTO_SLOT;
    }

    private void goToSlot() {
        if (!walkToPlace.isFinished()) {
            walkToPlace.tick();
            return;
        }
        state = State.ROTATE_SLOT;
    }

    private void rotateSlot() {
        BlockPos shulkerPos = getSlotShulkerPos(currentSlotIndex);
        Direction face = getInwardFace(currentSlotIndex);
        lookAt(shulkerPos, face);
        stepTimer = 5;
        state = State.OPEN_SLOT;
    }

    private void openSlot() {
        if (mc.player.getMainHandStack().getItem() instanceof BlockItem) {
            for (int i = 0; i < 9; i++) {
                if (mc.player.getInventory().getStack(i).isEmpty()) {
                    mc.player.getInventory().setSelectedSlot(i);
                    break;
                }
            }
        }

        BlockPos shulkerPos = getSlotShulkerPos(currentSlotIndex);

        if (mc.player.getEyePos().squaredDistanceTo(shulkerPos.toCenterPos()) > 9.0) {
            module.warning("距离过远，重新靠近 Slot %d", currentSlotIndex);
            walkToPlace.setTarget(getSlotWalkPos(currentSlotIndex));
            state = State.GOTO_SLOT;
            return;
        }

        Direction face = getInwardFace(currentSlotIndex);
        interactBlock(shulkerPos, face);
        stepTimer = 12;
        state = State.TAKE_ITEM;
    }

    private void takeItem() {
        if (!(mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler)) {
            if (stepTimer > 0) return;
            module.warning("Slot %d 潜影盒未能打开，跳过。", currentSlotIndex);
            state = State.SLOT_NEXT;
            return;
        }

        ScreenHandler handler = mc.player.currentScreenHandler;
        int sourceSlot = -1;
        for (int i = 0; i < 27; i++) {
            if (!handler.slots.get(i).getStack().isEmpty()) {
                sourceSlot = i;
                break;
            }
        }

        if (sourceSlot != -1) {
            int targetSlot = 27 + (currentSlotIndex - 1);
            mc.interactionManager.clickSlot(handler.syncId, sourceSlot, 0, SlotActionType.PICKUP, mc.player);
            mc.interactionManager.clickSlot(handler.syncId, targetSlot, 0, SlotActionType.PICKUP, mc.player);
        }

        state = State.CLOSE_SLOT;
        stepTimer = 6;
    }

    private void closeSlot() {
        mc.player.closeHandledScreen();
        state = State.SLOT_NEXT;
        stepTimer = 3;
    }

    private void slotNext() {
        currentSlotIndex++;
        state = State.SLOT_START;
    }

    // ==================== 4. 放置中心盒 ====================
    private void goToCenterPlace() {
        if (!walkToPlace.isFinished()) {
            walkToPlace.tick();
            return;
        }
        state = State.ROTATE_CENTER_PLACE;
    }

    private void rotateCenterPlace() {
        lookAt(origin.down(), Direction.UP);
        stepTimer = 5;
        state = State.PLACE_CENTER_BOX;
    }

    private void placeCenterBox() {
        if (!selectShulker()) {
            module.error("背包里找不到空盒，无法放置中心盒！");
            state = State.ERROR;
            return;
        }
        interactBlock(origin.down(), Direction.UP);
        stepTimer = 6;
        state = State.GOTO_CENTER_FILL;
    }

    // ==================== 5. 填装中心盒 ====================
    private void goToCenterFill() {
        walkToPlace.setTarget(origin.add(-2, 0, 0));
        state = State.ROTATE_CENTER_FILL;
    }

    private void rotateCenterFill() {
        if (!walkToPlace.isFinished()) {
            walkToPlace.tick();
            return;
        }
        lookAt(centerBoxPos, Direction.WEST);
        stepTimer = 5;
        state = State.OPEN_CENTER_FILL;
    }

    private void openCenterFill() {
        if (mc.player.getEyePos().squaredDistanceTo(centerBoxPos.toCenterPos()) > 9.0) {
            module.warning("距离中心盒过远，强制靠近...");
            walkToPlace.setTarget(origin.add(-2, 0, 0));
            state = State.GOTO_CENTER_FILL;
            return;
        }
        interactBlock(centerBoxPos, Direction.WEST);
        stepTimer = 12;
        state = State.FILL_CENTER;
    }

    private void fillCenter() {
        if (!(mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler)) {
            if (stepTimer > 0) return;
            module.error("无法打开中心潜影盒！");
            state = State.ERROR;
            return;
        }

        ScreenHandler handler = mc.player.currentScreenHandler;
        for (int i = 0; i < 27; i++) {
            int playerSlotId = 27 + i;
            if (!handler.slots.get(playerSlotId).getStack().isEmpty()) {
                mc.interactionManager.clickSlot(handler.syncId, playerSlotId, 0, SlotActionType.PICKUP, mc.player);
                mc.interactionManager.clickSlot(handler.syncId, i, 0, SlotActionType.PICKUP, mc.player);
            }
        }

        state = State.CLOSE_CENTER;
        stepTimer = 6;
    }

    private void closeCenter() {
        mc.player.closeHandledScreen();
        state = State.ROTATE_CENTER_MINE;
        stepTimer = 3;
    }

    // ==================== 6. 挖掘与拾取 ====================
    private void rotateCenterMine() {
        lookAt(centerBoxPos, Direction.WEST);
        stepTimer = 5;
        state = State.MINE_CENTER;
    }

    private void mineCenter() {
        MineSingleBlock.INSTANCE.stop();
        MineSingleBlock.INSTANCE.mine(centerBoxPos);

        preBoxCount = countShulkerBoxes();

        state = State.WAIT_MINE;
    }

    private void waitMine() {
        // ✅ 只要发现数量增加了，说明已经被吸进背包了
        if (countShulkerBoxes() > preBoxCount) {
            module.info("挖掘后盒子已直接吸附进背包，跳过拾取指令。");
            if (mc.getNetworkHandler() != null) {
                mc.getNetworkHandler().sendChatMessage("#stop");
            }
            proceedToOutput();
            return;
        }

        // 如果没捡到，且挖掘动作已经结束，进入发指令阶段
        if (MineSingleBlock.targetPos == null) {
            state = State.START_PICKUP;
            stepTimer = 10; // 给掉落物 10 tick 的生成时间
        }
    }

    private void startPickup() {
        walkToPlace.stop(); // 停止自定义走路，让 Baritone 接管

        // 再次检查，防止这 10 tick 内物品已经被吸进来了
        if (countShulkerBoxes() > preBoxCount) {
            proceedToOutput();
            return;
        }

        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendChatMessage("#pickup minecraft:shulker_box");
        }
        module.info("发送拾取指令，等待吸附...");

        state = State.WAIT_PICKUP;
        pickupTimer = 100; // 5秒超时
    }

    private void waitPickup() {
        // ✅ 只要数量比挖之前多了，就算捡到了
        if (countShulkerBoxes() > preBoxCount) {
            if (mc.getNetworkHandler() != null) {
                mc.getNetworkHandler().sendChatMessage("#stop");
            }
            module.info("成功捡到盒子！");
            proceedToOutput();
        } else {
            // 超时重发
            if (pickupTimer > 0) {
                pickupTimer--;
            } else {
                module.warning("拾取超时，重发 #pickup");
                if (mc.getNetworkHandler() != null) {
                    mc.getNetworkHandler().sendChatMessage("#pickup minecraft:shulker_box");
                }
                pickupTimer = 100;
            }
        }
    }

    private void proceedToOutput() {
        Direction side = getSideDirection(outputChestPos);
        walkToPlace.setTarget(outputChestPos.offset(side));
        state = State.GOTO_OUTPUT;
    }

    // ==================== 7. 放入输出箱 ====================
    private void goToOutput() {
        if (!walkToPlace.isFinished()) {
            walkToPlace.tick();
            return;
        }
        state = State.ROTATE_OUTPUT;
    }

    private void rotateOutput() {
        lookAt(outputChestPos, getSideDirection(outputChestPos));
        stepTimer = 5;
        state = State.OPEN_OUTPUT;
    }

    private void openOutput() {
        interactBlock(outputChestPos, getSideDirection(outputChestPos));
        stepTimer = 12;
        state = State.PUT_OUTPUT;
    }

    private void putOutput() {
        if (!(mc.player.currentScreenHandler instanceof GenericContainerScreenHandler)) {
            if (stepTimer > 0) return;
            module.error("未能打开输出箱！");
            state = State.ERROR;
            return;
        }

        for (Slot slot : mc.player.currentScreenHandler.slots) {
            if (slot.inventory != mc.player.getInventory()) continue;

            ItemStack stack = slot.getStack();
            if (stack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock) {
                // 把玩家背包里的潜影盒 Shift 点击放入箱子
                mc.interactionManager.clickSlot(mc.player.currentScreenHandler.syncId, slot.id, 0, SlotActionType.QUICK_MOVE, mc.player);
                break;
            }
        }
        state = State.CLOSE_OUTPUT;
        stepTimer = 6;
    }

    private void closeOutput() {
        mc.player.closeHandledScreen();
        state = State.LOOP_BACK;
        stepTimer = 6;
    }

    private void loopBack() {
        module.info("完成一个 Kit ！");
        state = State.GOTO_INPUT;
    }

    private void finish() {
        module.info("装配流程结束。");
        stop();
    }

    // ==================== 工具方法 ====================

    private int countShulkerBoxes() {
        int count = 0;
        if (mc.player == null) return 0;
        var inv = mc.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getStack(i);
            if (!stack.isEmpty() && stack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private BlockPos getSlotShulkerPos(int n) {
        BlockPos signPos = slotSigns.get(n);
        if (signPos != null) {
            return signPos.up();
        }
        if (n >= 1 && n <= 9) return origin.add(4 - (n - 1), 1, 5);
        else if (n >= 10 && n <= 18) return origin.add(-5, 1, 4 - (n - 10));
        else return origin.add(-4 + (n - 19), 1, -5);
    }

    private Direction getInwardFace(int n) {
        if (n >= 1 && n <= 9) return Direction.NORTH;
        else if (n >= 10 && n <= 18) return Direction.EAST;
        else return Direction.SOUTH;
    }

    private BlockPos getSlotWalkPos(int n) {
        if (n >= 1 && n <= 9) return origin.add(4 - (n - 1), 0, 4);
        else if (n >= 10 && n <= 18) return origin.add(-4, 0, 4 - (n - 10));
        else return origin.add(-4 + (n - 19), 0, -4);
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

    private boolean selectShulker() {
        if (mc.player == null || mc.interactionManager == null) return false;
        var inv = mc.player.getInventory();
        for (int i = 0; i < 9; i++) {
            ItemStack stack = inv.getStack(i);
            if (!stack.isEmpty() && stack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock) {
                inv.setSelectedSlot(i);
                return true;
            }
        }
        for (int i = 9; i < 36; i++) {
            ItemStack stack = inv.getStack(i);
            if (!stack.isEmpty() && stack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock) {
                mc.interactionManager.clickSlot(mc.player.playerScreenHandler.syncId, i, 0, SlotActionType.SWAP, mc.player);
                inv.setSelectedSlot(0);
                return true;
            }
        }
        return false;
    }
}