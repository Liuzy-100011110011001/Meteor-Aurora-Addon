package com.aurora.addon.modules.elytra.elytracollect;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.elytra.ElytraCollect;
import com.aurora.addon.modules.elytra.ElytraRouteCalculate;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.util.math.Vec3d;

import java.util.List;

public class WaypointLock extends Module {

    private static ElytraCollect c() { return ElytraCollect.cfg(); }

    private Vec3d prevTarget = null;

    public WaypointLock() {
        super(Aurora.CATEGORYELYTRA, "waypoint-lock",
            "锁定水平视角到WaypointReader路线中的下一个路径点");
    }

    @Override
    public void onActivate() {
        prevTarget = null;
    }

    @Override
    public void onDeactivate() {
        prevTarget = null;
    }

    /** Compute the locked yaw, or null if lock is not active. */
    private Float computeYaw() {
        if (mc.player == null || !c().waypointLockYaw()) return null;

        ElytraRouteCalculate reader = Modules.get().get(ElytraRouteCalculate.class);
        if (reader == null || !reader.isActive()) return null;

        List<Vec3d> route = reader.getRoute();
        if (route.isEmpty()) return null;

        Vec3d target = route.get(0);
        double dx = target.x - mc.player.getX();
        double dz = target.z - mc.player.getZ();
        return (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f;
    }

    @EventHandler
    private void onPreTick(TickEvent.Pre event) {
        Float yaw = computeYaw();
        if (yaw == null) return;
        mc.player.setYaw(yaw);
        if (c().waypointLockPitch()) mc.player.setPitch(0);
    }

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        Float yaw = computeYaw();
        if (yaw == null) return;

        mc.player.setYaw(yaw);
        if (c().waypointLockPitch()) mc.player.setPitch(0);

        // Notify on target change
        ElytraRouteCalculate reader = Modules.get().get(ElytraRouteCalculate.class);
        if (reader != null && reader.isActive()) {
            List<Vec3d> route = reader.getRoute();
            if (!route.isEmpty()) {
                Vec3d target = route.get(0);
                if (prevTarget == null || (int) prevTarget.x != (int) target.x || (int) prevTarget.z != (int) target.z) {
                    double dx = target.x - mc.player.getX();
                    double dz = target.z - mc.player.getZ();
                    info("锁定: " + (int) target.x + "," + (int) target.z
                        + "  距离: " + (int) Math.sqrt(dx * dx + dz * dz) + "m");
                    prevTarget = target;
                }
            }
        }
    }

    private void info(String msg) {
        if (c() == null) return;
        c().info("[路径点锁定]"+msg);
    }

    private void error(String msg) {
        if (c() == null) return;
        c().error("[路径点锁定]"+msg);
    }
}
