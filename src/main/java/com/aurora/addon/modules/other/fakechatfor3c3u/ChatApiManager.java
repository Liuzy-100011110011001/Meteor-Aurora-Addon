package com.aurora.addon.modules.other.fakechatfor3c3u;

import com.aurora.addon.modules.other.FakeChatFor3C3U;
import com.google.gson.*;
import com.mojang.serialization.JsonOps;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.text.TextCodecs;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public class ChatApiManager {
    private final FakeChatFor3C3U module;
    private final Queue<Text> chatQueue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread workerThread;
    private int lastMessageId = 0;

    private final HttpClient httpClient;

    public ChatApiManager(FakeChatFor3C3U module) {
        this.module = module;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public void start() {
        if (running.get()) return;
        running.set(true);
        workerThread = new Thread(this::pollLoop, "3C3U-Chat-Fetcher");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    public void stop() {
        running.set(false);
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        chatQueue.clear();
    }

    public Text pollMessage() {
        return chatQueue.poll();
    }

    public void triggerReplay() {}

    private void pollLoop() {
        while (running.get()) {
            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(module.apiUrl.get()))
                        .timeout(Duration.ofSeconds(15))
                        .header("Accept", "text/event-stream")
                        .header("User-Agent", "Mozilla/5.0")
                        .GET()
                        .build();

                HttpResponse<java.io.InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());

                if (response.statusCode() != 200) {
                    Thread.sleep(5000);
                    continue;
                }

                try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.ISO_8859_1))) {
                    String line;
                    while ((line = reader.readLine()) != null && running.get()) {
                        if (line.startsWith("data: ")) {
                            String jsonStr = line.substring(6).trim();
                            processData(jsonStr);
                        }
                    }
                }
                Thread.sleep(2000);
            } catch (Exception e) {
                if (running.get()) {
                    try { Thread.sleep(5000); } catch (InterruptedException ignored) {}
                }
            }
        }
    }

    private void processData(String jsonStr) {
        try {
            if (jsonStr.startsWith("{\"type\":\"players\"")) {
                JsonObject obj = JsonParser.parseString(jsonStr).getAsJsonObject();
                if (obj.has("playing") && obj.get("playing").isJsonArray()) {
                    JsonArray playersArray = obj.getAsJsonArray("playing");
                    List<String> newList = new ArrayList<>();
                    for (JsonElement p : playersArray) {
                        String rawName = p.getAsString();
                        String fixedName = new String(rawName.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
                        newList.add(fixedName);
                    }
                    FakeChatFor3C3U.remotePlayerList = newList;
                    FakeChatFor3C3U.onlineCount = newList.size();
                }
                if (obj.has("queue") && obj.get("queue").isJsonArray()) {
                    FakeChatFor3C3U.queueCount = obj.getAsJsonArray("queue").size();
                }
                return;
            }

            if (jsonStr.startsWith("{")) return;

            if (jsonStr.startsWith("[")) {
                JsonArray array = JsonParser.parseString(jsonStr).getAsJsonArray();
                for (JsonElement elem : array) {
                    if (!elem.isJsonObject()) continue;
                    JsonObject obj = elem.getAsJsonObject();

                    int id = obj.has("id") ? obj.get("id").getAsInt() : 0;
                    if (id > 0 && id <= lastMessageId) continue;
                    if (id > lastMessageId) lastMessageId = id;

                    int type = obj.has("type") ? obj.get("type").getAsInt() : -1;

                    if (type == 3 && !module.showPlayerChat.get()) continue;
                    if (type == 0 && !module.showSystemMsg.get()) continue;
                    if (type != 0 && type != 3) continue;

                    chatQueue.add(formatMessage(obj));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private Text formatMessage(JsonObject obj) {
        int type = obj.get("type").getAsInt();
        String rawData = obj.has("data") && !obj.get("data").isJsonNull() ? obj.get("data").getAsString() : "";
        String rawName = obj.has("name") && !obj.get("name").isJsonNull() ? obj.get("name").getAsString() : "Unknown";

        String fixedData = new String(rawData.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        String fixedName = new String(rawName.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);

        if (type == 3) {
            MutableText result = Text.empty();
            result.append(buildChatPrefix(fixedName));
            result.append(TextParser.parseColorCodes(fixedData));
            return result;

        } else if (type == 0) {
            String cleanMsg = fixedData.replace("§l", "").replace("§L", "")
                    .replace("(suicided)", "(自杀了)")
                    .replace("(Suicided)", "(自杀了)");

            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("((?:§[0-9a-fk-orA-FK-OR]|§#[0-9A-Fa-f]{6})*)([a-zA-Z0-9_|]+)(?=§r|$)");
            java.util.regex.Matcher matcher = pattern.matcher(cleanMsg);

            MutableText result = Text.empty();
            int lastEnd = 0;

            while (matcher.find()) {
                String colorCode = matcher.group(1);
                String matchName = matcher.group(2);

                if (matchName == null || matchName.trim().isEmpty()) continue;
                if (matchName.matches("[0-9A-Fa-f]{6}")) continue;

                result.append(TextParser.parseColorCodes(cleanMsg.substring(lastEnd, matcher.start())));

                String skinName = matchName.startsWith("||") ? matchName.substring(2) : matchName;
                result.append(getHeadIcon(skinName));
                result.append(TextParser.parseColorCodes(colorCode + matchName));

                lastEnd = matcher.end();
            }
            result.append(TextParser.parseColorCodes(cleanMsg.substring(lastEnd)));
            return result;
        }

        return TextParser.parseColorCodes(fixedData);
    }

    private Text buildChatPrefix(String name) {
        String skinName = name.startsWith("||") ? name.substring(2) : name;
        Style bracketStyle = Style.EMPTY.withColor(0xB3B8BC);

        return Text.empty()
                .append(Text.literal("«").setStyle(bracketStyle))
                .append(getHeadIcon(skinName))
                .append(Text.literal(name).setStyle(Style.EMPTY))
                .append(Text.literal("» ").setStyle(bracketStyle));
    }

    // 【核心修改】纯真实请求，没有任何兜底
    private Text getHeadIcon(String skinName) {
        String cleanName = skinName.startsWith("||") ? skinName.substring(2) : skinName;
        String queryName = cleanName.trim().isEmpty() ? "Steve" : cleanName;

        String iconJson = String.format("{\"type\":\"object\",\"object\":\"player\",\"player\":\"%s\",\"hat\":true}", queryName);
        var result = TextCodecs.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(iconJson));

        // 如果能解析出皮肤就返回，否则直接返回空文本，什么都不加
        return result.result().orElse(Text.empty());
    }
}