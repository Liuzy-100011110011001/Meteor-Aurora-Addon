package com.aurora.addon.modules.other.fakechatfor3c3u;

import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TextParser {
    private static final Pattern FORMAT_PATTERN = Pattern.compile("§#([0-9A-Fa-f]{6})|§([0-9a-fk-orA-FK-OR])");

    public static Text parseColorCodes(String input) {
        MutableText result = Text.empty();
        int currentIndex = 0;
        Style currentStyle = Style.EMPTY;

        Matcher matcher = FORMAT_PATTERN.matcher(input);

        while (matcher.find()) {
            if (matcher.start() > currentIndex) {
                String textPart = input.substring(currentIndex, matcher.start());
                result.append(Text.literal(textPart).setStyle(currentStyle));
            }

            if (matcher.group(1) != null) {
                int color = Integer.parseInt(matcher.group(1), 16);
                currentStyle = currentStyle.withColor(color);
            } else if (matcher.group(2) != null) {
                char code = matcher.group(2).charAt(0);
                Formatting formatting = Formatting.byCode(code);
                if (formatting != null) {
                    if (formatting.isColor()) {
                        currentStyle = currentStyle.withColor(formatting);
                    } else {
                        currentStyle = currentStyle.withFormatting(formatting);
                    }
                }
            }
            currentIndex = matcher.end();
        }

        if (currentIndex < input.length()) {
            result.append(Text.literal(input.substring(currentIndex)).setStyle(currentStyle));
        }

        return result;
    }
}