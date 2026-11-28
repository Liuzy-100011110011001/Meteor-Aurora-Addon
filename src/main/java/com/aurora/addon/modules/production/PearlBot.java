package com.aurora.addon.modules.production;

import com.aurora.addon.Aurora;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.ChunkDataEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.block.entity.SignText;
import net.minecraft.state.property.Properties;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PearlBot extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgTarget = settings.createGroup("目标");

    // ==================== 基础设置 ====================
    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
            .name("调试日志").description("把调试信息写入 logs/latest.log。")
            .defaultValue(true).build());

    private final Setting<String> triggerMessage = sgGeneral.add(new StringSetting.Builder()
            .name("触发消息").description("触发消息内容（全字匹配）。")
            .defaultValue("拉我").build());

    private final Setting<Boolean> replyEnabled = sgGeneral.add(new BoolSetting.Builder()
            .name("回复发送者").description("收到触发消息时是否向发送者回复。")
            .defaultValue(true).build());

    private final Setting<String> replyMessage = sgGeneral.add(new StringSetting.Builder()
            .name("回复内容").description("自定义回复内容。")
            .defaultValue("Loading Pearl...").visible(replyEnabled::get).build());

    private final Setting<Boolean> cancelMessage = sgGeneral.add(new BoolSetting.Builder()
            .name("取消消息显示").description("触发时是否取消这条聊天消息的显示。")
            .defaultValue(false).build());

    // ==================== 告示牌与偏移 ====================
    private final Setting<Integer> downOffset = sgTarget.add(new IntSetting.Builder()
            .name("向下偏移量").description("活板门位于匹配告示牌下方多少格。")
            .defaultValue(2).min(0).sliderRange(0, 5).build());

    private final Setting<Integer> forwardOffset = sgTarget.add(new IntSetting.Builder()
            .name("向前偏移量").description("活板门沿告示牌文字面朝外方向偏移多少格。")
            .defaultValue(0).min(0).sliderRange(0, 5).build());

    private final Setting<Integer> clickDelay = sgTarget.add(new IntSetting.Builder()
            .name("点击延迟").description("抵达目标后延迟多少 tick 再点击活板门。")
            .defaultValue(2).min(0).sliderRange(0, 20).build());

    private final Setting<Integer> signScanInterval = sgTarget.add(new IntSetting.Builder()
            .name("重扫间隔").description("每隔多少 tick 全量重扫一次已加载区块的牌子（兜底）。")
            .defaultValue(200).min(20).sliderRange(20, 1000).build());

    // ==================== 寻路设置 ====================
    private final Setting<Boolean> useBaritone = sgTarget.add(new BoolSetting.Builder()
            .name("使用寻路").description("距离过远时通过 Baritone 自动寻路到目标位置。")
            .defaultValue(true).build());

    private final Setting<Integer> interactDistance = sgTarget.add(new IntSetting.Builder()
            .name("交互距离").description("距离活板门多少格以内直接点击，不做寻路。")
            .defaultValue(3).min(1).sliderRange(1, 8).build());

    private final Setting<Double> arriveRadius = sgTarget.add(new DoubleSetting.Builder()
            .name("到达半径").description("寻路到达判定：与目标点水平距离小于该值视为到达。")
            .defaultValue(1.5).min(0.5).sliderRange(0.5, 5.0).build());

    // ==================== 内部状态 ====================
    private BlockPos pendingTrapdoorPos = null;
    private BlockPos pendingSignPos = null;
    private BlockPos pendingWalkTarget = null;
    private int pendingDelay = 0;

    private boolean pathing = false;
    private int pathTicks = 0;
    private boolean baritoneStarted = false;

    private static final int BARITONE_START_TICKS = 20;
    private static final int PATH_TIMEOUT_TICKS = 600;

    private final Map<String, Set<BlockPos>> signsByOwner = new HashMap<>();

    private String selfName;
    private String selfDisplayName;
    private String indexedWorld = "";
    private int ticksSinceScan = 0;

    private String learnedPrefixRegex;
    private String learnedSuffix;
    private Pattern runtimePattern;

    private String learningToken;
    private boolean learning = false;
    private int learningTicks;
    private final List<String> learningMessages = new ArrayList<>();

    private final Map<String, Long> recentMessages = new HashMap<>();
    private static final long DEDUP_WINDOW_MS = 300;

    private static final Pattern TIMESTAMP_PATTERN =
            Pattern.compile("^(?:<\\d{1,2}:\\d{2}:\\d{2}>|\\[\\d{1,2}:\\d{2}(?::\\d{2})?])\\s*");
    private static final Pattern BRACKET_PLACEHOLDER_PATTERN =
            Pattern.compile("\\[[^\\]]*\\]");
    private static final Pattern EMBEDDED_NAME_PATTERN =
            Pattern.compile("[A-Za-z0-9_]{3,16}");

    public PearlBot() {
        super(Aurora.CATEGORYPRODUCTION, "珍珠机器人", "收到指定私聊时，自动拉指定玩家珍珠");
    }

    // ==================== 生命周期 ====================
    @Override
    public void onActivate() {
        MeteorClient.EVENT_BUS.subscribe(this);

        pendingTrapdoorPos = null;
        pendingSignPos = null;
        pendingWalkTarget = null;
        pathing = false;
        pathTicks = 0;
        baritoneStarted = false;
        signsByOwner.clear();
        indexedWorld = "";
        ticksSinceScan = 0;
        learnedPrefixRegex = null;
        learnedSuffix = null;
        runtimePattern = null;
        learning = false;
        learningMessages.clear();
        recentMessages.clear();

        if (mc.player == null) { return; }

        selfName = mc.getSession().getUsername();
        if (selfName == null || selfName.isEmpty()) { return; }

        Text dnText = mc.player.getDisplayName();
        String rawDn = dnText != null ? dnText.getString() : selfName;
        selfDisplayName = parseSenderName(rawDn);
        if (selfDisplayName.isEmpty()) selfDisplayName = selfName;

        ensureCurrentWorld();
        scanLoadedSigns();
        startLearning();
    }

    @Override
    public void onDeactivate() {
        MeteorClient.EVENT_BUS.unsubscribe(this);
        if (pathing) {
            sendBaritone("#stop");
            pathing = false;
            baritoneStarted = false;
        }
        pendingTrapdoorPos = null;
        pendingSignPos = null;
        pendingWalkTarget = null;
        signsByOwner.clear();
        indexedWorld = "";
        learning = false;
        recentMessages.clear();
    }

    // ==================== 学习（无上限重试） ====================
    private void startLearning() {
        learning = true;
        learningTicks = 60;
        learningMessages.clear();
        learningToken = "PBTEST_" + Integer.toHexString(new Random().nextInt(0xFFFFFF));

        mc.player.networkHandler.sendChatCommand("msg " + selfDisplayName + " " + learningToken);
        debug("Learning with token {}", learningToken);
    }

    private void finishLearning() {
        learning = false;

        if (learningMessages.isEmpty()) {
            startLearning();
            return;
        }

        String received = null;
        int lastSIdx = -1;
        int lastTIdx = -1;

        for (String msg : learningMessages) {
            int sIdx = msg.indexOf(selfDisplayName);
            int tIdx = msg.indexOf(learningToken);
            if (sIdx < 0 || tIdx <= sIdx) continue;

            String suffix = msg.substring(sIdx + selfDisplayName.length(), tIdx);
            if (suffix.isEmpty()) continue;

            received = msg;
            lastSIdx = sIdx;
            lastTIdx = tIdx;
        }

        if (received == null) {
            startLearning();
            return;
        }

        String prefix = received.substring(0, lastSIdx);
        String suffix = received.substring(lastSIdx + selfDisplayName.length(), lastTIdx);

        learnedPrefixRegex = bracketToRegex(prefix);
        learnedSuffix = suffix;
        runtimePattern = Pattern.compile(
                "^" + learnedPrefixRegex + "(.+?)"
                        + Pattern.quote(learnedSuffix) + "(.+)$");

        info("私聊格式解析完成。");
    }

    private String bracketToRegex(String literal) {
        StringBuilder sb = new StringBuilder();
        Matcher m = BRACKET_PLACEHOLDER_PATTERN.matcher(literal);
        int last = 0;
        while (m.find()) {
            sb.append(Pattern.quote(literal.substring(last, m.start())));
            sb.append("\\[[^\\]]*\\]");
            last = m.end();
        }
        sb.append(Pattern.quote(literal.substring(last)));
        return sb.toString();
    }

    // ==================== 聊天监听 ====================
    @EventHandler
    private void onReceiveMessage(ReceiveMessageEvent event) {
        if (mc.player == null || mc.world == null) return;

        Text message = event.getMessage();
        if (message == null) return;

        String raw = message.getString().trim();
        if (raw.isEmpty()) return;

        String clean = stripTimestamp(raw);
        if (clean.contains("[珍珠机器人]")) return;
        if (isDuplicate(clean)) return;

        if (learning) {
            if (!clean.contains(learningToken)) return;
            learningMessages.add(clean);
            return;
        }

        if (runtimePattern == null) return;

        Matcher m = runtimePattern.matcher(clean);
        if (!m.matches()) return;

        String senderRaw = m.group(1);
        String body = m.group(2);

        String sender = parseSenderName(senderRaw);
        if (sender.isEmpty()) return;
        if (!EMBEDDED_NAME_PATTERN.matcher(sender).find()) return;
        if (!containsWholeWord(body, triggerMessage.get())) return;

        debug("Hit sender=[{}] body=[{}]", sender, body);

        if (replyEnabled.get()) replyToPlayer(sender, replyMessage.get());

        Set<String> keys = new HashSet<>();
        keys.add(normalizeForIndex(sender));
        String embedded = extractEmbeddedPlayerName(sender);
        if (embedded != null) keys.add(embedded);

        BlockPos signPos = findNearestSign(keys);
        if (signPos == null) {
            info("未找到 %s 的牌子。", sender);
            return;
        }

        BlockPos trapdoorPos = computeTrapdoorPos(signPos);
        if (trapdoorPos == null) return;

        if (mc.world.getBlockState(trapdoorPos).isAir()) {
            warning("活板门位置 %s 是空气。", trapdoorPos.toShortString());
            return;
        }

        if (pathing) { sendBaritone("#stop"); pathing = false; baritoneStarted = false; }

        pendingSignPos = signPos;
        pendingTrapdoorPos = trapdoorPos;
        pendingWalkTarget = null;

        double dist = distanceTo(trapdoorPos);

        if (dist <= interactDistance.get()) {
            pendingDelay = clickDelay.get();
        } else if (useBaritone.get()) {
            BlockPos walkTarget = findWalkTargetXZ(signPos);
            if (walkTarget == null) {
                warning("无法确定告示牌 %s 前方的落脚点。", signPos.toShortString());
                pendingTrapdoorPos = null;
                pendingSignPos = null;
                return;
            }
            pendingWalkTarget = walkTarget;

            sendBaritone("#goto " + walkTarget.getX() + " " + walkTarget.getY() + " " + walkTarget.getZ());
            pathing = true;
            pathTicks = 0;
            baritoneStarted = false;

            debug("Goto {} {} {} (dist {})",
                    walkTarget.getX(), walkTarget.getY(), walkTarget.getZ(), dist);
        } else {
            warning("距离活板门 %.1f 格超出范围，且未启用寻路。", dist);
            pendingTrapdoorPos = null;
            pendingSignPos = null;
            return;
        }

        if (cancelMessage.get()) event.cancel();
    }

    // ==================== 寻路 Y 对齐地面 ====================
    private BlockPos findWalkTargetXZ(BlockPos signPos) {
        if (mc.world == null) return null;

        BlockState signState = mc.world.getBlockState(signPos);
        Direction front = getSignFrontFacing(signState);
        BlockPos base = signPos.offset(front, forwardOffset.get() + 1);

        int groundY = findNearestGroundY(base.getX(), base.getZ(), signPos.getY());
        return new BlockPos(base.getX(), groundY, base.getZ());
    }

    private int findNearestGroundY(int x, int z, int refY) {
        int minY = mc.world.getBottomY() + 1;
        int maxY = mc.world.getBottomY() + mc.world.getHeight() - 1;
        int ref = MathHelper.clamp(refY, minY, maxY);

        for (int y = ref; y >= minY; y--) {
            if (isStandable(new BlockPos(x, y, z))) return y;
        }
        for (int y = ref + 1; y <= maxY; y++) {
            if (isStandable(new BlockPos(x, y, z))) return y;
        }
        return refY;
    }

    private boolean isStandable(BlockPos pos) {
        if (hasCollision(pos)) return false;
        if (hasCollision(pos.up())) return false;
        if (!hasCollision(pos.down())) return false;
        return true;
    }

    private boolean hasCollision(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        return !state.getCollisionShape(mc.world, pos).isEmpty();
    }

    // ==================== Tick ====================
    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (learning) {
            if (learningTicks-- <= 0) finishLearning();
            return;
        }

        if (++ticksSinceScan >= signScanInterval.get()) {
            ticksSinceScan = 0;
            scanLoadedSigns();
        }

        if (pathing) {
            pathTicks++;

            if (pendingWalkTarget == null || pendingTrapdoorPos == null) { stopPathing(); return; }

            if (!baritoneStarted) {
                if (pathTicks >= BARITONE_START_TICKS) baritoneStarted = true;
                return;
            }

            if (pathTicks > PATH_TIMEOUT_TICKS) {
                warning("寻路超时（%d 秒），已停止。", PATH_TIMEOUT_TICKS / 20);
                stopPathing();
                pendingTrapdoorPos = null;
                pendingSignPos = null;
                pendingWalkTarget = null;
                return;
            }

            double horiz = horizontalDistanceTo(pendingWalkTarget);
            if (horiz <= arriveRadius.get()) {
                sendBaritone("#stop");
                pathing = false;
                baritoneStarted = false;
                pendingDelay = clickDelay.get() + 2;
                debug("Arrived, horiz dist {}", horiz);
            }
            return;
        }

        if (pendingTrapdoorPos == null) return;
        if (mc.player == null || mc.world == null) {
            pendingTrapdoorPos = null;
            pendingSignPos = null;
            pendingWalkTarget = null;
            return;
        }

        if (pendingDelay > 0) { pendingDelay--; return; }

        BlockPos target = pendingTrapdoorPos;
        pendingTrapdoorPos = null;
        pendingSignPos = null;
        pendingWalkTarget = null;

        if (mc.world.getBlockState(target).isAir()) {
            warning("目标位置 %s 是空气，已取消。", target.toShortString());
            return;
        }

        aimAtBlock(target);

        BlockHitResult hitResult = new BlockHitResult(
                Vec3d.ofCenter(target), BlockUtils.getDirection(target), target, false);
        BlockUtils.interact(hitResult, Hand.MAIN_HAND, true);

        info("已点击活板门 %s。", target.toShortString());
    }

    // ==================== Baritone 指令 ====================
    private void sendBaritone(String cmd) {
        if (mc.player != null && mc.player.networkHandler != null) {
            mc.player.networkHandler.sendChatMessage(cmd);
        }
    }

    private void stopPathing() {
        if (pathing) {
            sendBaritone("#stop");
            pathing = false;
            baritoneStarted = false;
        }
    }

    // ==================== 视角旋转 ====================
    private void aimAtBlock(BlockPos pos) {
        Vec3d eyePos = mc.player.getEyePos();
        Vec3d targetCenter = Vec3d.ofCenter(pos);

        double dx = targetCenter.x - eyePos.x;
        double dy = targetCenter.y - eyePos.y;
        double dz = targetCenter.z - eyePos.z;
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx))) - 90.0F;
        float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horizontalDist)));

        yaw = MathHelper.wrapDegrees(yaw);
        pitch = MathHelper.clamp(pitch, -90.0F, 90.0F);

        Rotations.rotate(yaw, pitch);
    }

    // ==================== 距离计算 ====================
    private double distanceTo(BlockPos pos) {
        double dx = mc.player.getX() - (pos.getX() + 0.5);
        double dy = mc.player.getY() - (pos.getY() + 0.5);
        double dz = mc.player.getZ() - (pos.getZ() + 0.5);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private double horizontalDistanceTo(BlockPos pos) {
        double dx = mc.player.getX() - (pos.getX() + 0.5);
        double dz = mc.player.getZ() - (pos.getZ() + 0.5);
        return Math.sqrt(dx * dx + dz * dz);
    }

    // ==================== 发送者自解析 ====================
    private String parseSenderName(String before) {
        if (before == null || before.isEmpty()) return "";
        String s = BRACKET_PLACEHOLDER_PATTERN.matcher(before).replaceAll("").trim();
        if (s.isEmpty()) s = before.trim();
        int i = 0;
        int len = s.length();
        while (i < len) {
            int cp = s.codePointAt(i);
            if (isEmojiOrDecoration(cp) || Character.isWhitespace(cp)) {
                i += Character.charCount(cp);
                continue;
            }
            break;
        }
        return s.substring(i).trim();
    }

    private boolean isEmojiOrDecoration(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1FAFF)
                || (cp >= 0x2600 && cp <= 0x27BF)
                || (cp >= 0x2B00 && cp <= 0x2BFF);
    }

    // ==================== 去重 ====================
    private boolean isDuplicate(String clean) {
        long now = System.currentTimeMillis();
        recentMessages.entrySet().removeIf(e -> now - e.getValue() > DEDUP_WINDOW_MS);
        Long last = recentMessages.get(clean);
        recentMessages.put(clean, now);
        return last != null;
    }

    // ==================== 牌子索引 ====================
    @EventHandler
    private void onChunkData(ChunkDataEvent event) {
        if (!isActive() || mc.world == null) return;
        ensureCurrentWorld();
        indexChunk(event.chunk());
    }

    private void scanLoadedSigns() {
        if (mc.world == null) return;
        signsByOwner.clear();
        for (Chunk chunk : Utils.chunks()) {
            if (chunk instanceof WorldChunk worldChunk) indexChunk(worldChunk);
        }
    }

    private void indexChunk(WorldChunk chunk) {
        if (chunk == null) return;
        for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
            if (!(entry.getValue() instanceof SignBlockEntity sign)) continue;
            BlockPos pos = entry.getKey().toImmutable();
            indexSignText(sign.getFrontText(), pos);
            indexSignText(sign.getBackText(), pos);
        }
    }

    private void indexSignText(SignText signText, BlockPos pos) {
        if (signText == null) return;
        for (int line = 0; line < 4; line++) {
            Text text = signText.getMessage(line, false);
            if (text == null) continue;
            String raw = text.getString().trim();
            if (raw.isEmpty()) continue;

            String fullKey = normalizeForIndex(raw);
            if (!fullKey.isEmpty()) signsByOwner.computeIfAbsent(fullKey, k -> new HashSet<>()).add(pos);

            String embedded = extractEmbeddedPlayerName(raw);
            if (embedded != null && !embedded.equals(fullKey))
                signsByOwner.computeIfAbsent(embedded, k -> new HashSet<>()).add(pos);
        }
    }

    private String normalizeForIndex(String s) {
        return s.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    private String extractEmbeddedPlayerName(String s) {
        Matcher m = EMBEDDED_NAME_PATTERN.matcher(s);
        String best = null;
        int bestLen = 0;
        while (m.find()) {
            String t = m.group();
            if (t.length() > bestLen) { bestLen = t.length(); best = t; }
        }
        return best == null ? null : best.toLowerCase(Locale.ROOT);
    }

    private BlockPos findNearestSign(Set<String> keys) {
        if (mc.player == null || keys == null || keys.isEmpty()) return null;

        double px = mc.player.getX();
        double py = mc.player.getY();
        double pz = mc.player.getZ();

        BlockPos nearest = null;
        double nearestDist = Double.MAX_VALUE;
        Set<BlockPos> seen = new HashSet<>();

        for (String key : keys) {
            Set<BlockPos> candidates = signsByOwner.get(key);
            if (candidates == null) continue;
            for (BlockPos pos : candidates) {
                if (!seen.add(pos)) continue;
                double dx = px - (pos.getX() + 0.5);
                double dy = py - (pos.getY() + 0.5);
                double dz = pz - (pos.getZ() + 0.5);
                double d = dx * dx + dy * dy + dz * dz;
                if (d < nearestDist) { nearestDist = d; nearest = pos; }
            }
        }
        return nearest;
    }

    private int indexedSignCount() {
        return signsByOwner.values().stream().mapToInt(Set::size).sum();
    }

    private void ensureCurrentWorld() {
        if (mc.world == null) return;
        String world = mc.world.getRegistryKey().getValue().toString();
        if (world.equals(indexedWorld)) return;

        signsByOwner.clear();
        indexedWorld = world;
        pendingTrapdoorPos = null;
        pendingSignPos = null;
        pendingWalkTarget = null;
        if (pathing) stopPathing();
        scanLoadedSigns();
    }

    // ==================== 计算活板门位置 ====================
    private BlockPos computeTrapdoorPos(BlockPos signPos) {
        BlockState state = mc.world.getBlockState(signPos);
        Direction front = getSignFrontFacing(state);
        return signPos.offset(Direction.DOWN, downOffset.get())
                .offset(front, forwardOffset.get());
    }

    private Direction getSignFrontFacing(BlockState state) {
        if (state.contains(Properties.HORIZONTAL_FACING))
            return state.get(Properties.HORIZONTAL_FACING);
        if (state.contains(Properties.ROTATION)) {
            int rot = state.get(Properties.ROTATION);
            if (rot >= 14 || rot < 2) return Direction.SOUTH;
            if (rot < 6) return Direction.WEST;
            if (rot < 10) return Direction.NORTH;
            return Direction.EAST;
        }
        return Direction.NORTH;
    }

    // ==================== 工具方法 ====================
    private String stripTimestamp(String raw) {
        return TIMESTAMP_PATTERN.matcher(raw).replaceFirst("");
    }

    private boolean containsWholeWord(String text, String target) {
        if (target == null || target.isEmpty()) return false;
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(target)
                + "(?![\\p{L}\\p{N}])").matcher(text).find();
    }

    private void replyToPlayer(String playerName, String message) {
        if (playerName == null || playerName.isEmpty() || message == null || message.isEmpty()) return;
        if (mc.player == null || mc.player.networkHandler == null) return;
        mc.player.networkHandler.sendChatCommand("msg " + playerName + " " + message);
    }

    private void debug(String format, Object... args) {
        if (!debug.get()) return;
        MeteorClient.LOG.info("[PearlBot] " + format, args);
    }
}