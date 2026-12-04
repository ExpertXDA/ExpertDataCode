package ru.expertdatacode.client.mixin;

import java.io.File;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import ru.expertdatacode.client.RuntimeAssets;

@Pseudo
@Mixin(targets = "net.dimaskama.mcef.impl.MCEFApiImpl", remap = false)
abstract class McefRuntimeMixin {
    @ModifyArg(method = "<init>", at = @At(value = "INVOKE",
            target = "Lme/friwi/jcefmaven/CefAppBuilder;setInstallDir(Ljava/io/File;)V"))
    private File expertdata$sharedChromium(File original) {
        return RuntimeAssets.chromiumDirectory(original);
    }
}
