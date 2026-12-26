package ru.expertdatacode.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;
import ru.expertdatacode.WorkspaceWire;

public final class ExpertDataClient implements ClientModInitializer {
    static final RemoteWorkspace remote = new RemoteWorkspace();
    private final InvitationInbox invitations = new InvitationInbox(remote);
    private final WorkbenchSession workbench = new WorkbenchSession(
            FabricLoader.getInstance().getGameDir().resolve("expertdata"), remote);
    private KeyMapping open;
    private boolean openRequested;

    @Override public void onInitializeClient() {
        open = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.expertdata.open", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_F8, KeyMapping.Category.register(Identifier.fromNamespaceAndPath("expertdata", "ide"))));
        ClientTickEvents.END_CLIENT_TICK.register(game -> {
            ResourcePreview.tick(game);
            invitations.tick(game);
            if (openRequested) {
                openRequested = false;
                open(game, game.screen);
            }
            while (open.consumeClick()) if (game.screen == null) open(game, null);
        });
        ScreenEvents.AFTER_INIT.register((game, screen, width, height) -> {
            if (screen instanceof TitleScreen) {
                ScreenKeyboardEvents.afterKeyPress(screen).register((current, event) -> {
                    if (open.matches(event)) open(game, current);
                });
            }
        });
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) ->
            dispatcher.register(ClientCommandManager.literal("expertide").executes(context -> {
                openRequested = true;
                return 1;
            })));
        ClientPlayNetworking.registerGlobalReceiver(WorkspaceWire.Response.TYPE, (packet, context) -> remote.receive(packet));
        ClientPlayNetworking.registerGlobalReceiver(WorkspaceWire.Invitation.TYPE, (packet, context) ->
                invitations.receive(context.client(), packet));
        ClientPlayConnectionEvents.DISCONNECT.register((listener, game) -> {
            invitations.disconnected(game);
            remote.disconnected(new IOException("Minecraft disconnected"));
        });
        Identifier releaseBrowser = Identifier.fromNamespaceAndPath("expertdata", "release_browser");
        ClientLifecycleEvents.CLIENT_STOPPING.addPhaseOrdering(releaseBrowser, Event.DEFAULT_PHASE);
        ClientLifecycleEvents.CLIENT_STOPPING.register(releaseBrowser, game -> workbench.close());
    }

    private void open(Minecraft game, Screen parent) {
        if (!(parent instanceof WorkbenchScreen)) {
            KeyMapping.releaseAll();
            game.setScreen(new WorkbenchScreen(workbench, open, parent, WorkbenchSession.folder(game)));
        }
    }

    public static boolean routeKey(Minecraft game, KeyEvent event, int action) {
        if (!(game.screen instanceof WorkbenchScreen ide)) return false;
        if (action == GLFW.GLFW_RELEASE) ide.keyReleased(event);
        else if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT) ide.keyPressed(event);
        return true;
    }

    public static void resourceReloadFailed(Throwable failure) { ResourcePreview.failed(failure); }
}
