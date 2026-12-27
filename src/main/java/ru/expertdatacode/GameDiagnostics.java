package ru.expertdatacode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

public final class GameDiagnostics extends AbstractAppender implements AutoCloseable {
    private final Logger root = (Logger) LogManager.getRootLogger();
    private final ArrayDeque<Message> events = new ArrayDeque<>();
    private long index;
    private Message lastDataError;
    private Message lastResourceError;

    public GameDiagnostics(String name) {
        super(name, null, null, true, Property.EMPTY_ARRAY);
        start();
        root.addAppender(this);
    }

    @Override public synchronized void append(LogEvent event) {
        String logger = event.getLoggerName();
        if (event.getLevel().isMoreSpecificThan(Level.WARN)
                && (logger.startsWith("net.minecraft.") || logger.startsWith("net.fabricmc."))) {
            String message = event.getMessage().getFormattedMessage();
            Throwable thrown = event.getThrown();
            if (thrown != null) {
                while (thrown.getCause() != null && thrown.getCause() != thrown) thrown = thrown.getCause();
                message += ": " + thrown.getMessage();
            }
            if (message.length() > 4096) message = message.substring(0, 4096);
            events.addLast(new Message(++index, event.getLevel().name(), logger, message));
            Message latest = events.getLast();
            if (dataReloadError(latest)) lastDataError = latest;
            if (resourceReloadError(latest)) lastResourceError = latest;
            if (events.size() > 200) events.removeFirst();
        }
    }

    public synchronized long cursor() { return index; }

    public static boolean dataReloadError(Message event) {
        return event.level.equals("ERROR")
                && (event.source.matches(".*(Recipe|TagLoader|ServerFunction|Loot|Advancement|Reload|Resource).*")
                    || event.text.matches("(?is).*(failed to load function|couldn.t parse|couldn.t load tag|error loading registry|"
                        + "error loading recipe|failed to parse loot|parsing error loading custom advancement).*"));
    }

    public static boolean resourceReloadError(Message event) {
        return event.level.equals("ERROR")
                && (event.source.matches(".*(Model|Texture|Sound|Font|Atlas|Resource|Shader).*")
                    || event.text.matches("(?is).*(failed to load|unable to load|couldn.t load|error loading).*"
                        + "(model|texture|sound|font|atlas|shader).*"));
    }

    public synchronized List<Message> since(long cursor) {
        List<Message> result = new ArrayList<>();
        for (Message event : events) if (event.id > cursor) result.add(event);
        if (lastDataError != null && lastDataError.id > cursor && !result.contains(lastDataError)) result.addFirst(lastDataError);
        if (lastResourceError != null && lastResourceError.id > cursor && !result.contains(lastResourceError)) result.addFirst(lastResourceError);
        return result;
    }

    @Override public void close() {
        root.removeAppender(this);
        stop();
    }

    public record Message(long id, String level, String source, String text) {}
}
