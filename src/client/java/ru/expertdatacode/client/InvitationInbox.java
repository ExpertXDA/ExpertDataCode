package ru.expertdatacode.client;

import com.google.gson.JsonObject;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ru.expertdatacode.ExpertDataCode;
import ru.expertdatacode.WorkspaceWire;

final class InvitationInbox {
    private final RemoteWorkspace remote;
    private WorkspaceWire.Invitation pending;
    private long received;
    private ConfirmScreen dialog;
    private Screen parent;

    InvitationInbox(RemoteWorkspace remote) {
        this.remote = remote;
    }

    void receive(Minecraft game, WorkspaceWire.Invitation packet) {
        if (game.player == null || packet.equals(pending)) return;
        close(game);
        pending = packet;
        received = System.nanoTime();
        if (game.screen != null && !(game.screen instanceof WorkbenchScreen)) {
            game.player.displayClientMessage(label("waiting", packet.sender()), false);
        }
    }

    void tick(Minecraft game) {
        if (pending == null || game.player == null) return;
        if (System.nanoTime() - received >= TimeUnit.MINUTES.toNanos(2)) {
            close(game);
            pending = null;
            game.player.displayClientMessage(label("expired"), false);
            return;
        }
        if (dialog != null && game.screen != dialog) dialog = null;
        if (dialog != null || game.getOverlay() != null) return;
        if (game.screen != null && (!(game.screen instanceof WorkbenchScreen editor) || editor.session() == null)) return;
        parent = game.screen;
        dialog = new ConfirmScreen(accepted -> answer(game, accepted), label("title"),
                label("body", pending.sender()), label("accept"), label("decline"));
        game.setScreen(dialog);
    }

    private void answer(Minecraft game, boolean accepted) {
        if (pending == null || game.screen != dialog) return;
        var request = new JsonObject();
        request.addProperty("op", "answerInvite");
        request.addProperty("workspace", pending.workspace().toString());
        request.addProperty("token", pending.token().toString());
        request.addProperty("accepted", accepted);
        pending = null;
        close(game);
        var connection = game.getConnection();
        remote.request(request).whenComplete((value, error) -> game.execute(() -> {
            if (game.getConnection() != connection || game.player == null) return;
            Component message = error == null ? label(accepted ? "joined" : "rejected")
                    : label("failed", ExpertDataCode.errorText(error));
            game.player.displayClientMessage(message, false);
        }));
    }

    private void close(Minecraft game) {
        if (dialog != null && game.screen == dialog) game.setScreen(parent);
        dialog = null;
        parent = null;
    }

    void disconnected(Minecraft game) {
        pending = null;
        if (game.screen == dialog && dialog != null) game.setScreen(null);
        dialog = null;
        parent = null;
    }

    private static Component label(String key, Object... args) {
        return Component.translatable("invite.expertdata." + key, args);
    }
}
