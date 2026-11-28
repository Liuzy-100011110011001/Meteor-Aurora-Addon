package com.aurora.addon.gui;

import com.aurora.addon.mixin.ChatHudAccessor;
import com.aurora.addon.mixin.WTextBoxAccessor;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.WidgetScreen;
import meteordevelopment.meteorclient.gui.widgets.containers.WView;
import meteordevelopment.meteorclient.gui.widgets.input.WTextBox;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.hud.ChatHud;
import net.minecraft.client.gui.hud.ChatHudLine;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class ChatHistoryEditorScreen extends WidgetScreen {
    // 将类型改为 WView，它继承自 WVerticalList 并包含滚动逻辑
    private WView list;
    private final Map<ChatHudLine, WTextBox> editorMap = new LinkedHashMap<>();

    public ChatHistoryEditorScreen(GuiTheme theme, String title) {
        super(theme, title);
    }

    @Override
    public void initWidgets() {
        // 使用 WView 的匿名子类来获得滚动能力
        list = add(new WView() {}).expandX().widget();

        // WView 自带这些滚动配置字段
        // 可以在 initWidgets 中显式设置，也可以依赖 WView.init() 的默认值
        list.maxHeight = MinecraftClient.getInstance().getWindow().getScaledHeight() - theme.scale(128);
        list.scrollOnlyWhenMouseOver = true;
        list.hasScrollBar = true;

        loadHistory();
    }

    private void loadHistory() {
        ChatHud chatHud = MinecraftClient.getInstance().inGameHud.getChatHud();
        if (chatHud == null) return;

        List<ChatHudLine> messages = ((ChatHudAccessor) chatHud).getMessages();
        for (ChatHudLine line : messages) {
            String original = line.content().getString();
            // 注意：list 现在是 WView 类型，add 方法继承自 WVerticalList，用法不变
            WTextBox editor = list.add(theme.textBox(original)).expandX().widget();
            editorMap.put(line, editor);
        }
    }

    @Override
    public void onClosed() {
        super.onClosed();
        saveEdits();
    }

    private void saveEdits() {
        MinecraftClient mc = MinecraftClient.getInstance();
        ChatHud chatHud = mc.inGameHud.getChatHud();
        if (chatHud == null) return;

        ChatHudAccessor accessor = (ChatHudAccessor) chatHud;
        List<ChatHudLine> messages = accessor.getMessages();
        boolean changed = false;

        for (Map.Entry<ChatHudLine, WTextBox> entry : editorMap.entrySet()) {
            ChatHudLine originalLine = entry.getKey();
            String newText = ((WTextBoxAccessor) entry.getValue()).getText();
            if (newText.equals(originalLine.content().getString())) continue;

            List<StyleSegment> segments = new ArrayList<>();
            originalLine.content().visit((style, text) -> {
                segments.add(new StyleSegment(style, text));
                return Optional.empty();
            }, Style.EMPTY);

            int totalOriginalLen = 0;
            for (StyleSegment s : segments) totalOriginalLen += s.text.length();
            int newLen = newText.length();
            int charIndex = 0;

            MutableText rebuilt = Text.empty();
            for (int i = 0; i < segments.size(); i++) {
                StyleSegment seg = segments.get(i);
                int len;
                if (i == segments.size() - 1) {
                    len = newLen - charIndex;
                } else {
                    len = (int) Math.round((double) seg.text.length() / totalOriginalLen * newLen);
                    len = Math.max(0, Math.min(len, newLen - charIndex));
                }
                if (len > 0) {
                    String part = newText.substring(charIndex, charIndex + len);
                    rebuilt.append(Text.literal(part).setStyle(seg.style));
                    charIndex += len;
                }
            }

            if (rebuilt.getString().isEmpty()) {
                rebuilt = Text.literal("").setStyle(originalLine.content().getStyle());
            }

            ChatHudLine replacement = new ChatHudLine(
                    originalLine.creationTick(),
                    rebuilt,
                    originalLine.signature(),
                    originalLine.indicator()
            );

            int index = messages.indexOf(originalLine);
            if (index != -1) {
                messages.set(index, replacement);
                changed = true;
            }
        }

        if (changed) {
            accessor.invokeRefresh();
        }
    }

    private record StyleSegment(Style style, String text) {}
}