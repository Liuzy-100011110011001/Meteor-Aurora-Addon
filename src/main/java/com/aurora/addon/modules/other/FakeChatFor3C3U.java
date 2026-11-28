package com.aurora.addon.modules.other;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.other.fakechatfor3c3u.ChatApiManager;
import meteordevelopment.meteorclient.events.game.GameJoinedEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class FakeChatFor3C3U extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgChat = settings.createGroup("聊天栏");
    private final SettingGroup sgMetrics = settings.createGroup("伪造指标");

    public final Setting<Boolean> chat3c3u = sgGeneral.add(new BoolSetting.Builder().name("3C3U聊天").defaultValue(true).build());
    public final Setting<String> apiUrl = sgGeneral.add(new StringSetting.Builder().name("数据源地址").defaultValue("https://3c3u.info/api/events").build());

    public final Setting<Boolean> showPlayerChat = sgChat.add(new BoolSetting.Builder().name("显示玩家聊天").defaultValue(true).build());
    public final Setting<Boolean> showSystemMsg = sgChat.add(new BoolSetting.Builder().name("显示系统消息").defaultValue(true).build());

    public final Setting<Boolean> fakePlayerList = sgChat.add(new BoolSetting.Builder().name("伪造玩家列表").defaultValue(true).build());
    public final Setting<String> tablistVersion = sgChat.add(new StringSetting.Builder().name("版本号").defaultValue("26.1.2").build());
    public final Setting<String> tablistQQ = sgChat.add(new StringSetting.Builder().name("QQ群").defaultValue("1109572598").build());
    public final Setting<Integer> maxDisplayPerTick = sgChat.add(new IntSetting.Builder().name("每刻最多显示").defaultValue(1).min(1).sliderRange(1, 20).build());

    public final Setting<Boolean> fakeDelay = sgMetrics.add(new BoolSetting.Builder().name("伪造延迟").defaultValue(true).build());
    public final Setting<Integer> delayInterval = sgMetrics.add(new IntSetting.Builder().name("延迟变化间隔").defaultValue(5).min(1).sliderRange(1, 10).build());
    public final Setting<Integer> delayBase = sgMetrics.add(new IntSetting.Builder().name("延迟基准").defaultValue(50).min(0).sliderRange(0, 500).build());
    public final Setting<Integer> delayMin = sgMetrics.add(new IntSetting.Builder().name("延迟下限").defaultValue(20).min(0).sliderRange(0, 500).build());
    public final Setting<Integer> delayMax = sgMetrics.add(new IntSetting.Builder().name("延迟上限").defaultValue(100).min(0).sliderRange(0, 500).build());

    public static int fakePingValue = 50;

    public static List<String> remotePlayerList = new ArrayList<>();
    public static int onlineCount = 0;
    public static int queueCount = 0;

    private final Random random = new Random();
    private ChatApiManager apiManager;
    private long lastDelayUpdateTime = 0;

    public FakeChatFor3C3U() {
        super(Aurora.CATEGORYOTHER, "3C3U伪造", "在任意世界伪造3C3U服务器指标");
    }

    @Override
    public void onActivate() {
        fakePingValue = delayBase.get();
        lastDelayUpdateTime = System.currentTimeMillis();

        apiManager = new ChatApiManager(this);
        apiManager.start();
    }

    @Override
    public void onDeactivate() {
        if (apiManager != null) {
            apiManager.stop();
            apiManager = null;
        }
        remotePlayerList.clear();

        if (mc.inGameHud != null) {
            mc.inGameHud.getPlayerListHud().setHeader(null);
            mc.inGameHud.getPlayerListHud().setFooter(null);
        }
    }

    @EventHandler
    private void onGameJoin(GameJoinedEvent event) {
        if (apiManager != null) apiManager.triggerReplay();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        // 延迟波动（保证 5 格全绿）
        if (fakeDelay.get()) {
            long now = System.currentTimeMillis();
            if (now - lastDelayUpdateTime >= delayInterval.get() * 1000L) {
                lastDelayUpdateTime = now;
                int change = random.nextInt(15) - 5;
                fakePingValue += change;
                fakePingValue = Math.max(delayMin.get(), Math.min(delayMax.get(), fakePingValue));
            }
        }

        // 处理聊天
        if (chat3c3u.get() && apiManager != null) {
            int count = 0;
            while (count < maxDisplayPerTick.get()) {
                Text msg = apiManager.pollMessage();
                if (msg == null) break;
                mc.inGameHud.getChatHud().addMessage(msg);
                count++;
            }
        }

        // 渲染 Header 和 Footer
        if (fakePlayerList.get() && mc.inGameHud != null && mc.player != null) {
            // ================= 【Header】顶部标题与分割线 =================
            MutableText header = Text.empty();

            // 3C3U 红粉->蓝渐变 加粗
            header.append(Text.literal("3").setStyle(Style.EMPTY.withColor(0xAA00AA).withBold(true)))
                    .append(Text.literal("C").setStyle(Style.EMPTY.withColor(0x8E1CC6).withBold(true)))
                    .append(Text.literal("3").setStyle(Style.EMPTY.withColor(0x7139E3).withBold(true)))
                    .append(Text.literal("U").setStyle(Style.EMPTY.withColor(0x5555FF).withBold(true)))
                    .append(Text.literal(" "))
                    .append(Text.literal(String.valueOf(tablistVersion)).formatted(Formatting.GOLD))
                    .append(Text.literal("\n===LINE==="))
                    .append(Text.literal("\n\n<").formatted(Formatting.DARK_GRAY));

            // ================= 【Footer】底部统计信息 =================
            MutableText footer = Text.empty();

            // 蓝灰色 (0x8A95A5)
            Style blueGrayStyle = Style.EMPTY.withColor(0x8A95A5);

            // 1. 统计文本（数字深灰，文字蓝灰）
            footer.append(Text.literal(">\n").formatted(Formatting.DARK_GRAY))
                    .append(Text.literal(String.valueOf(onlineCount + queueCount)).formatted(Formatting.DARK_GRAY))
                    .append(Text.literal(" online players ").setStyle(blueGrayStyle))
                    .append(Text.literal("| ").setStyle(blueGrayStyle))
                    .append(Text.literal(String.valueOf(queueCount)).formatted(Formatting.DARK_GRAY))
                    .append(Text.literal(" in queue\n\n").setStyle(blueGrayStyle));

            // 2. 网址 (灰色)
            footer.append(Text.literal("3c3u.org\n").formatted(Formatting.GRAY));

            // 3. 群号 (橙色 0xFFAA00)
            footer.append(Text.literal("群号" + tablistQQ).setStyle(Style.EMPTY.withColor(0xFFAA00)));

            // 应用渲染
            mc.inGameHud.getPlayerListHud().setHeader(header);
            mc.inGameHud.getPlayerListHud().setFooter(footer);
        }
    }
}