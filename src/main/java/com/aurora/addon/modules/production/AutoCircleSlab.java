package com.aurora.addon.modules.production;

import com.aurora.addon.Aurora;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.*;
import net.minecraft.util.shape.VoxelShape;

import java.util.*;
import java.util.stream.Stream;

public class AutoCircleSlab extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRender  = settings.createGroup("渲染");
    private final SettingGroup sgPlace   = settings.createGroup("铺方块");

    // ==================== 通用 ====================
    private final Setting<BlockPos> origin = sgGeneral.add(new BlockPosSetting.Builder()
            .name("原点坐标").defaultValue(new BlockPos(0, 64, 0)).build());

    private final Setting<Integer> radius = sgGeneral.add(new IntSetting.Builder()
            .name("半径").defaultValue(128).min(1).max(256).sliderRange(1, 256).build());

    // ==================== 渲染 ====================
    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder()
            .name("启用渲染").defaultValue(true).build());

    private final Setting<SettingColor> shellColor = sgRender.add(new ColorSetting.Builder()
            .name("球壳颜色").defaultValue(new SettingColor(0, 255, 200, 200)).build());

    private final Setting<Boolean> renderSpawnable = sgRender.add(new BoolSetting.Builder()
            .name("渲染可刷怪方块").defaultValue(true).build());

    private final Setting<SettingColor> spawnableColor = sgRender.add(new ColorSetting.Builder()
            .name("可刷怪方块颜色").defaultValue(new SettingColor(255, 200, 0, 255)).build());

    private final Setting<Double> spawnableThickness = sgRender.add(new DoubleSetting.Builder()
            .name("薄片厚度").defaultValue(0.05).min(0.01).max(0.5).sliderRange(0.01, 0.2).build());

    // ==================== 铺方块 ====================
    private final Setting<Boolean> placeEnabled = sgPlace.add(new BoolSetting.Builder()
            .name("启用铺方块").defaultValue(false).build());

    public enum PlaceMode {
        NONE,
        DELAY_MOVEMENT,
        MOVEMENT_POST;

        public boolean canMultiRotPlace() {
            return this == NONE;
        }
    }

    private final Setting<PlaceMode> placeMode = sgPlace.add(new EnumSetting.Builder<PlaceMode>()
            .name("放置模式")
            .defaultValue(PlaceMode.MOVEMENT_POST)
            .build());

    private final Setting<List<Block>> blockWhitelist = sgPlace.add(new BlockListSetting.Builder()
            .name("方块白名单")
            .defaultValue(
                    Blocks.WHITE_CARPET, Blocks.ORANGE_CARPET, Blocks.MAGENTA_CARPET,
                    Blocks.LIGHT_BLUE_CARPET, Blocks.YELLOW_CARPET, Blocks.LIME_CARPET,
                    Blocks.PINK_CARPET, Blocks.GRAY_CARPET, Blocks.LIGHT_GRAY_CARPET,
                    Blocks.CYAN_CARPET, Blocks.PURPLE_CARPET, Blocks.BLUE_CARPET,
                    Blocks.BROWN_CARPET, Blocks.GREEN_CARPET, Blocks.RED_CARPET,
                    Blocks.BLACK_CARPET,
                    Blocks.RAIL, Blocks.POWERED_RAIL, Blocks.DETECTOR_RAIL, Blocks.ACTIVATOR_RAIL,
                    Blocks.STONE_SLAB, Blocks.COBBLESTONE_SLAB, Blocks.SMOOTH_STONE_SLAB,
                    Blocks.OAK_SLAB, Blocks.SPRUCE_SLAB, Blocks.BIRCH_SLAB,
                    Blocks.DEEPSLATE_BRICK_SLAB, Blocks.SANDSTONE_SLAB, Blocks.MUD_BRICK_SLAB
            ).build());

    private final Setting<Integer> placeDelay = sgPlace.add(new IntSetting.Builder()
            .name("放置间隔(tick)").defaultValue(1).min(1).max(20).build());

    private final Setting<Integer> maxSpawnableRadius = sgPlace.add(new IntSetting.Builder()
            .name("可刷怪收集半径上限")
            .description("超过此半径的位置不收集。")
            .defaultValue(128).min(16).max(512).sliderRange(16, 256).build());

    private final Setting<Integer> rebuildInterval = sgPlace.add(new IntSetting.Builder()
            .name("自动刷新间隔(tick)")
            .description("0 = 不自动重建（推荐）")
            .defaultValue(0).min(0).max(200).build());

    private final Setting<Double> reachDistance = sgPlace.add(new DoubleSetting.Builder()
            .name("交互距离").defaultValue(4.5).min(3.0).max(6.0).sliderRange(3.0, 6.0).build());

    private final Setting<Boolean> swingHand = sgPlace.add(new BoolSetting.Builder()
            .name("挥手动画").defaultValue(true).build());

    // ==================== 状态 ====================
    // 对齐 PlayerStateManager.lastYaw/lastPitch
    private float lastYaw = 0f;
    private float lastPitch = 0f;

    // RotationManager 的 pending 状态
    private Vec2f pendingRotation = null;
    private boolean currentInQueue = false;
    private long queueTick = 0;
    private final List<Packet<?>> queuedPackets = new ArrayList<>();

    // MOVEMENT_POST 的 pending 状态
    private PendingPostPlace pendingPostPlace = null;
    private float savedPitch = 0f;
    private float savedYaw = 0f;
    private boolean rotationSaved = false;

    // 简化版 SequencedActionManager：防止重复放置
    private final Map<BlockPos, Long> pendingPlaces = new HashMap<>();
    private static final int PENDING_TIMEOUT_TICKS = 10;

    private int placeTimer = 0;
    private boolean lastAdd = false;

    private static class PendingPostPlace {
        final BlockHitResult hit;
        final Hand hand;
        final boolean swing;
        PendingPostPlace(BlockHitResult hit, Hand hand, boolean swing) {
            this.hit = hit; this.hand = hand; this.swing = swing;
        }
    }

    // ==================== 缓存 ====================
    private static class CachedBlock {
        final int x, y, z, excludeDir;
        CachedBlock(int x, int y, int z, int m) { this.x = x; this.y = y; this.z = z; this.excludeDir = m; }
    }
    private static class SpawnableBlock {
        final int x, y, z;
        SpawnableBlock(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
    }
    private final ArrayList<CachedBlock> cachedBlocks = new ArrayList<>();
    private final ArrayList<SpawnableBlock> cachedSpawnable = new ArrayList<>();

    private boolean cacheDirty = true;
    private long lastRebuildTick = 0;
    private boolean lastPlayerInside = false;
    private double lastOx, lastOy, lastOz, lastR;
    private final double[] cx = new double[1];
    private final double[] cy = new double[1];
    private final double[] cz = new double[1];

    public AutoCircleSlab() {
        super(Aurora.CATEGORYPRODUCTION, "自动铺半砖", "渲染球形区域，自动为区域内可刷怪方块铺半砖");
    }

    @Override
    public void onActivate() {
        cacheDirty = true;
        placeTimer = 0;
        pendingPlaces.clear();
        pendingRotation = null;
        pendingPostPlace = null;
        queuedPackets.clear();
        currentInQueue = false;
        queueTick = 0;
        rotationSaved = false;
        savedPitch = 0f;
        savedYaw = 0f;
        if (mc.player != null) {
            lastYaw = mc.player.getYaw();
            lastPitch = mc.player.getPitch();
        }
    }

    // ==================== 追踪 lastYaw/lastPitch + 拦截暂存 ====================
    // 对齐 RotationManager.onQueuePacket：currentInQueue 时拦截所有 outbound 包
    @EventHandler(priority = EventPriority.LOWEST)
    private void onPacketSend(PacketEvent.Send event) {
        if (event.isCancelled()) return;

        if (event.packet instanceof PlayerMoveC2SPacket packet) {
            if (packet.changesLook()) {
                lastYaw = packet.getYaw(lastYaw);
                lastPitch = packet.getPitch(lastPitch);
            }
            return;
        }

        // 对齐 RotationManager.onQueuePacket：currentInQueue 时拦截所有非移动包
        if (currentInQueue) {
            event.cancel();
            queuedPackets.add(event.packet);
        }
    }

    // ==================== Tick.Pre：发起放置 ====================
    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        if (mc.world == null || mc.player == null) return;

        // 对齐 onQueuePacket 的 5 tick 超时复位
        long now = mc.world.getTime();
        if (currentInQueue && queueTick < now - 5) {
            currentInQueue = false;
            queuedPackets.clear();
        }

        // 输入阶段发起放置
        if (placeEnabled.get() && !cachedSpawnable.isEmpty()) {
            if (++placeTimer >= placeDelay.get()) {
                placeTimer = 0;
                tryPlaceOne();
            }
        }
    }

    // ==================== Tick.Post：移动包之后发包 + 缓存重建 ====================
    @EventHandler
    private void onTickPost(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;

        // MOVEMENT_POST：移动包之后首次构造并发出交互包
        if (pendingPostPlace != null) {
            PendingPostPlace p = pendingPostPlace;
            pendingPostPlace = null;
            interactBlock(p.hand, p.hit, p.swing);
        }

        // DELAY_MOVEMENT：移动包之后放行被拦截的包
        if (currentInQueue) {
            flushOutBound();
        }

        // pendingRotation 在本 tick 已使用完毕
        pendingRotation = null;

        if (!render.get() && !placeEnabled.get()) return;

        long now = mc.world.getTime();

        // 清理过期 pendingPlaces
        if (now % 20 == 0) {
            pendingPlaces.entrySet().removeIf(e -> now - e.getValue() > PENDING_TIMEOUT_TICKS);
        }

        // 缓存重建
        BlockPos op = origin.get();
        double ox = op.getX() + 0.5, oy = op.getY() + 0.5, oz = op.getZ() + 0.5;
        double r = radius.get();
        Vec3d eye = mc.player.getEyePos();
        double dx = eye.x - ox, dy = eye.y - oy, dz = eye.z - oz;
        boolean nowInside = dx * dx + dy * dy + dz * dz < r * r;

        boolean needRebuild = cacheDirty
                || nowInside != lastPlayerInside
                || ox != lastOx || oy != lastOy || oz != lastOz
                || r != lastR;
        if (!needRebuild && rebuildInterval.get() > 0 && now - lastRebuildTick >= rebuildInterval.get()) {
            needRebuild = true;
        }
        if (needRebuild) {
            lastOx = ox; lastOy = oy; lastOz = oz;
            lastR = r;
            lastPlayerInside = nowInside;
            lastRebuildTick = now;
            cacheDirty = false;
            rebuildCache(ox, oy, oz, r, nowInside);
        }
        // pendingRotation 在本 tick 已使用完毕
        pendingRotation = null;

// 对齐 LegalMovementManager.postProgress 的 restoreRotation
        if (rotationSaved) {
            rotationSaved = false;
            setEntityPitchSafe(mc.player, savedPitch);
            setPlayerYawSafe(mc.player, savedYaw);
        }
    }

    // ==================== 每 tick 找最近目标，走 handlePlaceMode ====================
    private void tryPlaceOne() {
        Vec3d eye = mc.player.getEyePos();

        BlockPos bestTarget = null;
        BlockHitResult bestHit = null;
        double bestDistSq = Double.MAX_VALUE;

        Iterator<SpawnableBlock> iter = cachedSpawnable.iterator();
        while (iter.hasNext()) {
            SpawnableBlock sb = iter.next();
            BlockPos target = new BlockPos(sb.x, sb.y + 1, sb.z);
            BlockState cur = mc.world.getBlockState(target);
            if (!cur.isAir() && !cur.isReplaceable()) {
                iter.remove();
                continue;
            }
            Long pendingTime = pendingPlaces.get(target);
            if (pendingTime != null && mc.world.getTime() - pendingTime < PENDING_TIMEOUT_TICKS) {
                continue;
            }
            BlockHitResult hit = findPlaceHit(target);
            if (hit == null) continue;
            if (eye.distanceTo(hit.getPos()) > reachDistance.get()) continue;

            double d = eye.squaredDistanceTo(target.toCenterPos());
            if (d < bestDistSq) {
                bestDistSq = d;
                bestTarget = target;
                bestHit = hit;
            }
        }

        if (bestHit == null || bestTarget == null) return;

        if (doPlace(bestTarget, bestHit)) {
            pendingPlaces.put(bestTarget, mc.world.getTime());
        }
    }

    // ==================== doPlace：换手后不换回 ====================
    private boolean doPlace(BlockPos pos, BlockHitResult hit) {
        Item item = findAnyWhitelistedItem();
        if (item == null) return false;

        // 确保物品在主手（可能在快捷栏或背包）
        if (!ensureItemInMainHand(item)) return false;

        // 直接走 handlePlaceMode，无换回 callback
        return handlePlaceMode(hit, Hand.MAIN_HAND, swingHand.get());
    }

    // ==================== 对齐 InteractionTasks.handlePlaceMode ====================
    private boolean handlePlaceMode(BlockHitResult result, Hand hand, boolean swing) {
        boolean directlyHit = canDirectHit(result);
        switch (placeMode.get()) {
            case NONE -> {
                interactBlock(hand, result, swing);
                return true;
            }
            case DELAY_MOVEMENT -> {
                if (!directlyHit) {
                    Vec2f rotation = computeBlockRotation(result.getBlockPos());
                    if (rotation == null) return false;
                    pendingRotation = rotation;
                    // 对齐 pushImportantRotation：保存原始朝向
                    savedPitch = mc.player.getPitch();
                    savedYaw = mc.player.getYaw();
                    rotationSaved = true;
                    setEntityPitchSafe(mc.player, rotation.x);
                    setPlayerYawSafe(mc.player, rotation.y);
                    startQueuePacket();
                }
                interactBlock(hand, result, swing);
                return true;
            }
            case MOVEMENT_POST -> {
                if (!directlyHit) {
                    Vec2f rotation = computeBlockRotation(result.getBlockPos());
                    if (rotation == null) return false;
                    pendingRotation = rotation;
                    // 对齐 pushImportantRotation：保存原始朝向
                    savedPitch = mc.player.getPitch();
                    savedYaw = mc.player.getYaw();
                    rotationSaved = true;
                    setEntityPitchSafe(mc.player, rotation.x);
                    setPlayerYawSafe(mc.player, rotation.y);
                    pendingPostPlace = new PendingPostPlace(result, hand, swing);
                    return false;
                } else {
                    interactBlock(hand, result, swing);
                    return true;
                }
            }
            default -> throw new IllegalStateException("Unhandled mode: " + placeMode.get());
        }
    }

    // ==================== 对齐 InteractionTasks.interactBlock ====================
    private ActionResult interactBlock(Hand hand, BlockHitResult result, boolean swing) {
        Vec2f storePY = new Vec2f(mc.player.getPitch(), mc.player.getYaw());
        mc.player.setPitch(this.lastPitch);
        mc.player.setYaw(this.lastYaw);
        ActionResult actionResult = mc.interactionManager.interactBlock(mc.player, hand, result);
        mc.player.setPitch(storePY.x);
        mc.player.setYaw(storePY.y);
        if (swing && actionResult.isAccepted()) {
            mc.player.swingHand(hand);
        }
        return actionResult;
    }

    // ==================== 对齐 RotationManager.startQueuePacket ====================
    private void startQueuePacket() {
        queueTick = mc.world.getTime();
        currentInQueue = true;
    }

    // ==================== 对齐 PacketManager.flushOutBound ====================
    // 直接发送原包，不重新生成 sequence，保证 SequencedActionManager / Grim 的 ACK 跟踪一致
    private void flushOutBound() {
        currentInQueue = false;
        if (mc.getNetworkHandler() == null) {
            queuedPackets.clear();
            return;
        }
        List<Packet<?>> toSend = new ArrayList<>(queuedPackets);
        queuedPackets.clear();
        for (Packet<?> packet : toSend) {
            mc.getNetworkHandler().sendPacket(packet);
        }
    }

    // ==================== 对齐 InteractionTasks.canDirectHit ====================
    private boolean canDirectHit(BlockHitResult result) {
        return canRaycastHit(mc.player, this.lastPitch, this.lastYaw,
                result.getBlockPos(), getBlockReachDistance());
    }

    // ==================== 对齐 RaycastUtils.canRaycastHit ====================
    private static boolean canRaycastHit(PlayerEntity player, float pitch, float yaw, BlockPos pos, double distance) {
        Vec3d vec3d = player.getEyePos();
        Vec3d look = pitchYawToRotation(pitch, yaw);
        Vec3d raycast = look.normalize().multiply(distance);
        Box targetBox = new Box(pos);
        return targetBox.raycast(vec3d, vec3d.add(raycast)).isPresent();
    }

    // ==================== 对齐 InteractExtra.getBlockReachDistance ====================
    private double getBlockReachDistance() {
        return mc.player.getAttributeValue(EntityAttributes.BLOCK_INTERACTION_RANGE)
                + (mc.player.hasVehicle() ? 1.0 : 0.0);
    }

    // ==================== 对齐 RotationManager.ofBlock + fluctuateBlockRaycast ====================
    private Vec2f computeBlockRotation(BlockPos pos) {
        Vec3d feet = new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        Box box = new Box(pos);
        double range = getBlockReachDistance();
        Vec3d fallbackEye = feet.add(0, mc.player.getEyeHeight(mc.player.getPose()), 0);

        Vec3d ray = getPotentialEyeHeights(feet)
                .filter(eyePos -> box.squaredMagnitude(eyePos) <= range * range)
                .map(eyePos -> {
                    Vec3d r = raycastDirection(box, eyePos, range);
                    if (box.raycast(eyePos, eyePos.add(r.multiply(range))).isPresent()) {
                        return r;
                    }
                    return null;
                })
                .filter(Objects::nonNull)
                .findFirst()
                .orElseGet(() -> raycastDirection(box, fallbackEye, range));

        Vec2f direct = rotationToPitchYaw(ray.normalize());
        return fluctuateBlockRaycast(pos, feet, direct);
    }

    // ==================== 对齐 InteractExtra.getPotentialEyeHeights（默认不开启 grim 扩展） ====================
    private Stream<Vec3d> getPotentialEyeHeights(Vec3d pos) {
        return Stream.of(pos.add(0, mc.player.getEyeHeight(mc.player.getPose()), 0));
    }

    // ==================== 对齐 RayCastCalculator.raycastDirection ====================
    private static Vec3d raycastDirection(Box box, Vec3d eyePos, double range) {
        Vec3d centerDirection = box.getCenter().subtract(eyePos).normalize();
        double raycastDistance = Math.max(0.0D, range - 0.09178D);
        if (box.raycast(eyePos, eyePos.add(centerDirection.multiply(raycastDistance))).isPresent()) {
            return centerDirection;
        }
        Vec3d point = magnitudePoint(box.expand(-1.0E-7), eyePos);
        return point.subtract(eyePos).normalize();
    }

    // ==================== 对齐 MathUtils.magnitudePoint ====================
    private static Vec3d magnitudePoint(Box box, Vec3d point) {
        double x = MathHelper.clamp(point.x, box.minX, box.maxX);
        double y = MathHelper.clamp(point.y, box.minY, box.maxY);
        double z = MathHelper.clamp(point.z, box.minZ, box.maxZ);
        return new Vec3d(x, y, z);
    }

    // ==================== 对齐 RotationManager.fluctuateBlockRaycast ====================
    private Vec2f fluctuateBlockRaycast(BlockPos pos, Vec3d feet, Vec2f direct) {
        if (pos == null) return direct;
        float pitch = quantize(direct.x);
        float yaw = quantize(direct.y);
        Vec2f candidate = new Vec2f(pitch, yaw);
        if (!canRayCast(feet, pos, candidate.x, candidate.y)) candidate = direct;
        yaw = candidate.y;
        int sign = lastAdd ? 1 : -1;
        lastAdd = !lastAdd;
        for (int i = 0; i < 8; i++) {
            Vec2f adjusted = new Vec2f(pitch, quantize(yaw + sign * 0.1F));
            if (canRayCast(feet, pos, adjusted.x, adjusted.y)) {
                candidate = adjusted;
                yaw = adjusted.y;
            }
        }
        return candidate;
    }

    private static float quantize(float angle) {
        return Math.round(angle * 10.0F) / 10.0F;
    }

    // ==================== 对齐 RayCastCalculator.canRayCast ====================
    private boolean canRayCast(Vec3d pos, BlockPos target, float pitch, float yaw) {
        Box box = new Box(target);
        double range = getBlockReachDistance();
        Vec3d direction = pitchYawToRotation(pitch, yaw).normalize();
        return getPotentialEyeHeights(pos).anyMatch(eyePos ->
                box.raycast(eyePos, eyePos.add(direction.multiply(range))).isPresent());
    }

    // ==================== 对齐 EntityUtils.rotationToPitchYaw / pitchYawToRotation ====================
    private static Vec3d pitchYawToRotation(float pitch, float yaw) {
        float f = pitch * 0.017453292F;
        float g = -yaw * 0.017453292F;
        float h = MathHelper.cos(g);
        float i = MathHelper.sin(g);
        float j = MathHelper.cos(f);
        float k = MathHelper.sin(f);
        return new Vec3d(i * j, -k, h * j);
    }

    private static Vec2f rotationToPitchYaw(Vec3d vec) {
        return new Vec2f(rotationToPitch(vec), rotationToYaw(vec));
    }

    private static float rotationToYaw(Vec3d vec) {
        vec = vec.normalize();
        return (float) Math.toDegrees(Math.atan2(-vec.x, vec.z));
    }

    private static float rotationToPitch(Vec3d vec) {
        vec = vec.normalize();
        return (float) Math.toDegrees(Math.asin(-vec.y));
    }

    // ==================== 对齐 EntityUtils.setEntityPitchSafe / PlayerStateManager.setPlayerYawSafe ====================
    private static float getSafeYawDiff(float oldYaw, float newYaw) {
        float diff = newYaw - oldYaw;
        float normalizedDiff = (diff % 360.0F + 720.0F + 180.0F) % 360.0F - 180.0F;
        if (oldYaw > 1000 && normalizedDiff > 179) {
            normalizedDiff -= 360.0F;
        } else if (oldYaw < -1000 && normalizedDiff < -179) {
            normalizedDiff += 360.0F;
        }
        return normalizedDiff;
    }

    private static float getSafeYaw(float oldYaw, float newYaw) {
        return oldYaw + getSafeYawDiff(oldYaw, newYaw);
    }

    private static float getSafePitch(float newPitch) {
        if (newPitch < 90.0F + 1E-5 && newPitch > -90.0F - 1E-5) return newPitch;
        return (newPitch % 180.0F + 720.0F + 90.0F) % 180.0F - 90.0F;
    }

    private static void setEntityPitchSafe(Entity entity, float newPitch) {
        entity.setPitch(getSafePitch(newPitch));
    }

    private static void setPlayerYawSafe(PlayerEntity player, float newYaw) {
        player.setYaw(getSafeYaw(player.getYaw(), newYaw));
    }

    // ==================== 缓存重建 ====================
    private void rebuildCache(double c0x, double c0y, double c0z, double r, boolean playerInside) {
        cx[0] = c0x; cy[0] = c0y; cz[0] = c0z;

        if (render.get()) {
            rebuildShell(c0x, c0y, c0z, r, playerInside);
        } else {
            cachedBlocks.clear();
        }

        cachedSpawnable.clear();
        boolean collectSpawnable = renderSpawnable.get() || placeEnabled.get();
        if (collectSpawnable) {
            int spawnR = (int) Math.min(Math.ceil(r), maxSpawnableRadius.get());
            if (spawnR > 0) {
                double spawnRSq = (double) spawnR * spawnR;
                int sMinX = (int) Math.floor(c0x - spawnR);
                int sMaxX = (int) Math.ceil (c0x + spawnR);
                int sMinY = (int) Math.floor(c0y - spawnR);
                int sMaxY = (int) Math.ceil (c0y + spawnR);
                int sMinZ = (int) Math.floor(c0z - spawnR);
                int sMaxZ = (int) Math.ceil (c0z + spawnR);

                for (int x = sMinX; x <= sMaxX; x++) {
                    for (int y = sMinY; y <= sMaxY; y++) {
                        for (int z = sMinZ; z <= sMaxZ; z++) {
                            double px = x + 0.5, py = y + 0.5, pz = z + 0.5;
                            double ddx = px - c0x, ddy = py - c0y, ddz = pz - c0z;
                            if (ddx * ddx + ddy * ddy + ddz * ddz > spawnRSq) continue;
                            BlockPos pos = new BlockPos(x, y, z);
                            BlockState state = mc.world.getBlockState(pos);
                            if (state.isOpaque() && mc.world.getBlockState(pos.up()).isAir()) {
                                cachedSpawnable.add(new SpawnableBlock(x, y, z));
                            }
                        }
                    }
                }
            }
        }
    }

    private void rebuildShell(double c0x, double c0y, double c0z, double r, boolean playerInside) {
        double outerRSq = r * r;
        double innerR = r - 1.0;
        double innerRSq = innerR * innerR;

        int minY = (int) Math.floor(c0y - r);
        int maxY = (int) Math.ceil (c0y + r);
        int minZ = (int) Math.floor(c0z - r);
        int maxZ = (int) Math.ceil (c0z + r);

        Long2IntOpenHashMap shellMap = new Long2IntOpenHashMap();

        for (int y = minY; y <= maxY; y++) {
            double dy = (y + 0.5) - c0y;
            double dy2 = dy * dy;
            for (int z = minZ; z <= maxZ; z++) {
                double dz = (z + 0.5) - c0z;
                double dz2 = dz * dz;
                double outerX2 = outerRSq - dy2 - dz2;
                if (outerX2 < 0) continue;

                double outerXLen = Math.sqrt(outerX2);
                int minX = (int) Math.ceil(c0x - outerXLen);
                int maxX = (int) Math.floor(c0x + outerXLen);

                for (int x = minX; x <= maxX; x++) {
                    double dx = (x + 0.5) - c0x;
                    double d2 = dx * dx + dy2 + dz2;
                    if (d2 > outerRSq) continue;
                    if (d2 < innerRSq) continue;
                    shellMap.put(BlockPos.asLong(x, y, z), 0);
                }
            }
        }

        cachedBlocks.clear();
        for (Long2IntOpenHashMap.Entry entry : shellMap.long2IntEntrySet()) {
            long packed = entry.getLongKey();
            int x = BlockPos.unpackLongX(packed);
            int y = BlockPos.unpackLongY(packed);
            int z = BlockPos.unpackLongZ(packed);
            int excludeDir = computeExcludeDir(x, y, z, outerRSq, shellMap, playerInside);
            if (excludeDir == 0x3F) continue;
            cachedBlocks.add(new CachedBlock(x, y, z, excludeDir));
        }
    }

    private int computeExcludeDir(int x, int y, int z, double outerRSq,
                                  Long2IntOpenHashMap shellMap, boolean playerInside) {
        int mask = 0;
        for (Direction dir : Direction.values()) {
            int nx = x + dir.getOffsetX(), ny = y + dir.getOffsetY(), nz = z + dir.getOffsetZ();
            long neighborPacked = BlockPos.asLong(nx, ny, nz);
            if (shellMap.containsKey(neighborPacked)) { mask |= 1 << dir.ordinal(); continue; }
            boolean neighborInside = isInside(nx + 0.5, ny + 0.5, nz + 0.5, outerRSq);
            boolean visibleBySide = playerInside ? neighborInside : !neighborInside;
            if (!visibleBySide) mask |= 1 << dir.ordinal();
        }
        return mask;
    }

    // ==================== 渲染 ====================
    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (!render.get()) return;
        if (!cachedBlocks.isEmpty()) {
            SettingColor c = shellColor.get();
            SettingColor fill = new SettingColor(c.r, c.g, c.b, Math.max(10, (int) (c.a * 0.2)));
            for (CachedBlock b : cachedBlocks) {
                event.depthRenderer.box(b.x, b.y, b.z, b.x + 1, b.y + 1, b.z + 1,
                        fill, c, ShapeMode.Both, b.excludeDir);
            }
        }
        if (renderSpawnable.get() && !cachedSpawnable.isEmpty()) {
            SettingColor c = spawnableColor.get();
            SettingColor fill = new SettingColor(c.r, c.g, c.b, Math.max(20, (int) (c.a * 0.5)));
            double t = spawnableThickness.get();
            for (SpawnableBlock b : cachedSpawnable) {
                double y = b.y + 1.0;
                event.renderer.box(b.x, y, b.z, b.x + 1, y + t, b.z + 1,
                        fill, c, ShapeMode.Both, 0);
            }
        }
    }

    // ==================== 在快捷栏 + 背包中查找可用方块 ====================
    private Item findAnyWhitelistedItem() {
        List<Block> whitelist = blockWhitelist.get();
        var inv = mc.player.getInventory();
        // 先找快捷栏（0-8）
        for (int i = 0; i < 9; i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.isEmpty()) continue;
            if (whitelist.contains(Block.getBlockFromItem(stack.getItem()))) return stack.getItem();
        }
        // 再找背包（9-35）
        for (int i = 9; i < 36; i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.isEmpty()) continue;
            if (whitelist.contains(Block.getBlockFromItem(stack.getItem()))) return stack.getItem();
        }
        return null;
    }

    // ==================== 对齐 MovTasks.sendPacketsForInventoryAction ====================
    // 对齐 InvExtra.wrapInvTask：clickSlot 前发送 sprint 切换信号包，让 Grim 识别为 inventory action
    private void sendPacketsForInventoryAction() {
        if (mc.player == null || mc.getNetworkHandler() == null) return;
        if (mc.player.isSprinting()) {
            mc.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(
                    mc.player, ClientCommandC2SPacket.Mode.STOP_SPRINTING));
            mc.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(
                    mc.player, ClientCommandC2SPacket.Mode.START_SPRINTING));
        }
    }

    // ==================== 确保物品在主手，不换回 ====================
    private boolean ensureItemInMainHand(Item item) {
        var inv = mc.player.getInventory();
        int currentSlot = inv.getSelectedSlot();

        // 已经在主手
        if (inv.getStack(currentSlot).isOf(item)) return true;

        // 在快捷栏其他格：直接切 selected slot（对齐 swapInventoryHotBar，不发送 inventory-action 信号包）
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isOf(item)) {
                inv.setSelectedSlot(i);
                if (mc.getNetworkHandler() != null) {
                    mc.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(i));
                }
                return true;
            }
        }

        // 在背包：用 SWAP 把物品换到当前 selected slot（对齐 InvExtra.wrapInvTask）
        var handler = mc.player.currentScreenHandler;
        for (int i = 9; i < 36; i++) {
            if (inv.getStack(i).isOf(item)) {
                OptionalInt slotIndex = handler.getSlotIndex(inv, i);
                if (slotIndex.isPresent() && slotIndex.getAsInt() >= 0) {
                    // 对齐 InvExtra.wrapInvTask：clickSlot 前发送 inventory-action 信号包
                    sendPacketsForInventoryAction();
                    mc.interactionManager.clickSlot(
                            handler.syncId, slotIndex.getAsInt(), currentSlot,
                            SlotActionType.SWAP, mc.player);
                    return true;
                }
            }
        }
        return false;
    }

    private BlockHitResult findPlaceHit(BlockPos pos) {
        BlockPos down = pos.down();
        BlockState downState = mc.world.getBlockState(down);
        if (!downState.isAir() && downState.getFluidState().isEmpty() && downState.isOpaque()) {
            Vec3d hp = getSupportHitPos(down, downState, Direction.UP);
            if (hp != null) return new BlockHitResult(hp, Direction.UP, down, false);
        }
        for (Direction d : Direction.values()) {
            if (d == Direction.DOWN) continue;
            BlockPos nb = pos.offset(d);
            BlockState nbState = mc.world.getBlockState(nb);
            if (nbState.isAir() || !nbState.getFluidState().isEmpty() || !nbState.isOpaque()) continue;
            Direction face = d.getOpposite();
            Vec3d hp = getSupportHitPos(nb, nbState, face);
            if (hp != null) return new BlockHitResult(hp, face, nb, false);
        }
        return null;
    }

    private Vec3d getSupportHitPos(BlockPos supportPos, BlockState supportState, Direction face) {
        VoxelShape shape = supportState.getOutlineShape(mc.world, supportPos);
        if (shape.isEmpty()) {
            shape = supportState.getCollisionShape(mc.world, supportPos);
        }
        Direction.Axis axis = face.getAxis();
        boolean positive = face.getDirection() == Direction.AxisDirection.POSITIVE;
        double offset = 0.5;
        if (!shape.isEmpty()) {
            switch (axis) {
                case X -> offset = positive ? shape.getMax(Direction.Axis.X) : shape.getMin(Direction.Axis.X);
                case Y -> offset = positive ? shape.getMax(Direction.Axis.Y) : shape.getMin(Direction.Axis.Y);
                case Z -> offset = positive ? shape.getMax(Direction.Axis.Z) : shape.getMin(Direction.Axis.Z);
            }
        }
        double x = supportPos.getX() + 0.5;
        double y = supportPos.getY() + 0.5;
        double z = supportPos.getZ() + 0.5;
        switch (axis) {
            case X -> x = supportPos.getX() + offset;
            case Y -> y = supportPos.getY() + offset;
            case Z -> z = supportPos.getZ() + offset;
        }
        return new Vec3d(x, y, z);
    }

    private boolean isInside(double px, double py, double pz, double rSq) {
        double dx = px - cx[0], dy = py - cy[0], dz = pz - cz[0];
        return dx * dx + dy * dy + dz * dz < rSq;
    }
}