package com.example.gojo.client;

import com.example.gojo.AbilityPayload;
import com.example.gojo.EnergyPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

public class GojoModClient implements ClientModInitializer {

    private static float energy = 1000f;
    private static final float MAX = 1000f;
    private static boolean infinity = false;
    private static boolean sixEyes = false;

    // Порядок = номера способностей в GojoManager:
    // 0 Бесконечность, 1 Шесть глаз, 2 Синий, 3 Красный, 4 Фиолетовый, 5 Домен, 6 Телепорт, 7 RCT
    private static final String[] NAMES = {"infinity", "six_eyes", "blue", "red", "purple", "domain", "teleport", "rct"};
    private static final int[] DEFAULT_KEYS = {
            GLFW.GLFW_KEY_Z, GLFW.GLFW_KEY_N, GLFW.GLFW_KEY_X, GLFW.GLFW_KEY_C,
            GLFW.GLFW_KEY_V, GLFW.GLFW_KEY_B, GLFW.GLFW_KEY_G, GLFW.GLFW_KEY_H
    };

    @Override
    public void onInitializeClient() {
        KeyBinding[] keys = new KeyBinding[NAMES.length];
        for (int i = 0; i < NAMES.length; i++) {
            keys[i] = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                    "key.gojo." + NAMES[i], InputUtil.Type.KEYSYM, DEFAULT_KEYS[i], "category.gojo"));
        }

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;
            for (int i = 0; i < keys.length; i++) {
                while (keys[i].wasPressed()) {
                    ClientPlayNetworking.send(new AbilityPayload(i));
                }
            }
        });

        ClientPlayNetworking.registerGlobalReceiver(EnergyPayload.ID, (payload, context) -> {
            energy = payload.energy();
            infinity = payload.infinity();
            sixEyes = payload.sixEyes();
        });

        HudRenderCallback.EVENT.register((ctx, tickCounter) -> {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc.player == null || mc.options.hudHidden) return;

            int x = 10, y = 10, barW = 100;
            int filled = (int) (barW * Math.max(0f, Math.min(1f, energy / MAX)));
            ctx.fill(x - 1, y - 1, x + barW + 1, y + 7, 0xFF000000);
            ctx.fill(x, y, x + barW, y + 6, 0xFF222244);
            ctx.fill(x, y, x + filled, y + 6, sixEyes ? 0xFF66CCFF : 0xFF8A5CF6);

            ctx.drawTextWithShadow(mc.textRenderer, "Проклятая энергия: " + (int) energy, x, y + 10, 0xFFFFFF);
            if (infinity) ctx.drawTextWithShadow(mc.textRenderer, "Бесконечность", x, y + 22, 0x66CCFF);
            if (sixEyes) ctx.drawTextWithShadow(mc.textRenderer, "Шесть глаз", x, y + 34, 0x66CCFF);
        });
    }
}
