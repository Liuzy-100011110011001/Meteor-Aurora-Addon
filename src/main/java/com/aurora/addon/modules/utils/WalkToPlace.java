package com.aurora.addon.modules.utils;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

public class WalkToPlace {
    private final MinecraftClient mc = MinecraftClient.getInstance();
    private BlockPos target = null;
    private boolean active = false;

    private int stuckTimer = 0;
    private Vec3d lastPos = null;

    public void setTarget(BlockPos target) {
        this.target = target;
        this.active = true;
        this.stuckTimer = 0;
        this.lastPos = null;
    }

    /** 是否已经到达目标并停稳 */
    public boolean isFinished() {
        return !active;
    }

    /** 停止行走并释放所有相关按键 */
    public void stop() {
        this.active = false;
        this.target = null;
        if (mc.options != null) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
        }
    }

    /** 每 tick 调用一次，处理行走逻辑 */
    public void tick() {
        if (!active || target == null || mc.player == null) return;

        // 目标方块的中心点
        double targetX = target.getX() + 0.5;
        double targetZ = target.getZ() + 0.5;

        double dx = targetX - mc.player.getX();
        double dz = targetZ - mc.player.getZ();
        double distSq = dx * dx + dz * dz;
        double dist = Math.sqrt(distSq);

        // 获取当前水平速度
        double vx = mc.player.getVelocity().x;
        double vz = mc.player.getVelocity().z;
        double speedSq = vx * vx + vz * vz;

        // 如果距离很近(小于0.3格)且速度极慢，判定为已到达并停稳
        if (dist < 0.3 && speedSq < 0.01) {
            stop();
            return;
        }

        // 计算朝向目标的 Yaw（原版坐标系：-Z 为北）
        float targetYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));

        // 平滑调整视角，避免过快旋转引起怀疑
        mc.player.setYaw(targetYaw);

        // 模拟按键：一直前进，距离远时疾跑
        mc.options.forwardKey.setPressed(true);
        mc.options.sprintKey.setPressed(dist > 2.0);

        // 简单的防卡死逻辑：如果玩家被方块卡住，自动跳跃
        if (lastPos != null) {
            double dxPos = mc.player.getX() - lastPos.x;
            double dyPos = mc.player.getY() - lastPos.y;
            double dzPos = mc.player.getZ() - lastPos.z;
            double movedSq = dxPos * dxPos + dyPos * dyPos + dzPos * dzPos;

            if (movedSq < 0.0001 && mc.player.isOnGround()) {
                stuckTimer++;
                if (stuckTimer > 10) { // 卡住 10 tick 强制跳一下
                    mc.options.jumpKey.setPressed(true);
                }
            } else {
                stuckTimer = 0;
                mc.options.jumpKey.setPressed(false);
            }
        }
        // 记录当前位置供下个 tick 对比
        lastPos = new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());
    }
}