package ru.expertdatacode;

import java.io.IOException;

public final class WorkspaceFailure extends IOException {
    public final String code;

    public WorkspaceFailure(String code, String message) {
        super(message);
        this.code = code;
    }

    public static String code(Throwable error) {
        while (error != null) {
            if (error instanceof WorkspaceFailure failure) return failure.code;
            error = error.getCause();
        }
        return null;
    }
}
