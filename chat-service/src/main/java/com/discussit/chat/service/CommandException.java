package com.discussit.chat.service;

/**
 * A command was rejected; reported back to the issuing user as an ERROR event.
 */
public class CommandException extends RuntimeException {

    private final String code;

    public CommandException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static CommandException forbidden() {
        return new CommandException("FORBIDDEN", "Missing permission");
    }

    public static CommandException invalid(String message) {
        return new CommandException("INVALID", message);
    }

    public static CommandException notFound(String what) {
        return new CommandException("NOT_FOUND", what + " not found");
    }
}
