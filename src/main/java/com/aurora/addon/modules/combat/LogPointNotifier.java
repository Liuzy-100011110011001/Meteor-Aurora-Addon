package com.aurora.addon.modules.combat;

import com.aurora.addon.Aurora;
import meteordevelopment.meteorclient.systems.modules.Module;

public class LogPointNotifier extends Module {
    public LogPointNotifier() {
        super(Aurora.CATEGORYCOMBAT, "登出点通知器", "玩家在视野登出时，自动保存登出点并且上线时通知");
    }
}
