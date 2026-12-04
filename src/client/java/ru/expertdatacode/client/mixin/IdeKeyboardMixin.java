package ru.expertdatacode.client.mixin;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.expertdatacode.client.ExpertDataClient;

@Mixin(KeyboardHandler.class)
abstract class IdeKeyboardMixin {
    @Shadow @Final private Minecraft minecraft;

    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void expertdata$routeWorkbenchKey(long window, int action, KeyEvent event, CallbackInfo callback) {
        if (window == minecraft.getWindow().handle() && ExpertDataClient.routeKey(minecraft, event, action)) callback.cancel();
    }
}
