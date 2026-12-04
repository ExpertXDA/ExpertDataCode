package ru.expertdatacode.client.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.expertdatacode.client.ExpertDataClient;

@Mixin(Minecraft.class)
abstract class ResourceReloadMixin {
    @Inject(method = "rollbackResourcePacks", at = @At("HEAD"))
    private void expertdata$reportReloadFailure(Throwable failure, @Coerce Object cookie, CallbackInfo info) {
        ExpertDataClient.resourceReloadFailed(failure);
    }
}
