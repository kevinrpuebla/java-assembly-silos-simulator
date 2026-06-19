import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

// Parses single-silo assembly text and full puzzle files into structured objects.
public final class Parser {
    // Valid label names: letters, digits, and underscores only.
    private static final Pattern LABEL_PATTERN = Pattern.compile("[A-Za-z0-9_]+");

    // Parsed result for one silo: executable instructions and label-to-index map.
    public record ParsedProgram(List<Command> instructions, Map<String, Integer> labelToInstructionIndex) {
        public ParsedProgram {
            instructions = List.copyOf(instructions);
            labelToInstructionIndex = Map.copyOf(labelToInstructionIndex);
        }
    }

    // Thrown when the parser encounters invalid syntax. Includes line number and source text.
    public static final class ParseException extends IllegalArgumentException {
        private final int lineNumber;
        private final String lineText;

        public ParseException(int lineNumber, String lineText, String message) {
            super("Line " + lineNumber + ": " + message + " | Source: " + lineText);
            this.lineNumber = lineNumber;
            this.lineText = lineText;
        }

        // Returns the line number where the error occurred.
        public int lineNumber() {
            return lineNumber;
        }

        // Returns the source line that caused the error.
        public String lineText() {
            return lineText;
        }
    }

    // Parses one silo program from a single string.
    public ParsedProgram parse(String programText) {
        Objects.requireNonNull(programText, "programText cannot be null");
        String[] raw = programText.split("\\R", -1);
        return parse(List.of(raw));
    }

    // Parses one silo program from a list of raw lines.
    public ParsedProgram parse(List<String> rawLines) {
        Objects.requireNonNull(rawLines, "rawLines cannot be null");

        List<Command> instructions = new ArrayList<>();
        Map<String, Integer> labels = new LinkedHashMap<>();

        for (int index = 0; index < rawLines.size(); index++) {
            int lineNumber = index + 1;
            String originalLine = Objects.requireNonNullElse(rawLines.get(index), "");
            String line = stripComment(originalLine).trim();

            if (line.isEmpty()) {
                continue;
            }

            if (isLabel(line)) {
                String label = parseLabelDefinition(line, lineNumber, originalLine);
                if (labels.containsKey(label)) {
                    throw new ParseException(lineNumber, originalLine, "Duplicate label: " + label);
                }
                labels.put(label, instructions.size());
                continue;
            }

            instructions.add(parseInstruction(line, lineNumber, originalLine));
        }

        return new ParsedProgram(instructions, labels);
    }

    /**
     * Used to act as a helper method to validate the names of inp/out
     * @param line inputted line
     * @param lineNumber coordinate alongside it
     * @param originalLine initial state
     * @return a correctly syntaxed string to be catered to the GUI later
     */
    private String[] normalizeCoordinateTokens(String line, int lineNumber, String originalLine) {
        String[] rawTokens = line.trim().split("\\s+");

        if (rawTokens.length == 2) {
            return rawTokens;
        }

        //Accept spaced negative form like: "- 1 0" => "-1", "0"
        if (rawTokens.length == 3 && "-".equals(rawTokens[0])) {
            return new String[] { "-" + rawTokens[1], rawTokens[2] };
        }

        throw new ParseException(lineNumber, originalLine,
                "Stream coordinate must be exactly two integers: [row] [col]");
    }

    // Parses a full puzzle file from one text block.
    public Factory parseFactory(String fileText) {
        Objects.requireNonNull(fileText, "fileText cannot be null");
        String[] raw = fileText.split("\\R", -1);
        return parseFactory(List.of(raw));
    }

    // Parses a full puzzle file from raw lines: title, instructions, GRID, silo programs, streams.
    public Factory parseFactory(List<String> rawLines) {
        Objects.requireNonNull(rawLines, "rawLines cannot be null");

        int index = 0;
        index = skipEmptyLines(rawLines, index);
        if (index >= rawLines.size()) {
            throw new ParseException(1, "", "Puzzle input is empty");
        }

        String title = rawLines.get(index).trim();
        int titleLineNumber = index + 1;
        if (title.isEmpty()) {
            throw new ParseException(titleLineNumber, rawLines.get(index), "Title cannot be empty");
        }
        index++;

        List<String> instructions = new ArrayList<>();
        boolean foundGrid = false;
        while (index < rawLines.size()) {
            String line = rawLines.get(index).trim();
            if (line.isEmpty()) {
                index++;
                continue;
            }

            if ("GRID".equals(line)) {
                foundGrid = true;
                index++;
                break;
            }

            instructions.add(rawLines.get(index).trim());
            index++;
        }

        if (!foundGrid) {
            throw new ParseException(rawLines.size(), "", "Missing GRID section");
        }

        index = skipEmptyLines(rawLines, index);
        if (index >= rawLines.size()) {
            throw new ParseException(rawLines.size(), "", "Missing grid dimensions after GRID");
        }

        String dimensionsLine = rawLines.get(index).trim();
        String[] dimensions = dimensionsLine.split("\\s+");
        if (dimensions.length != 2) {
            throw new ParseException(index + 1, rawLines.get(index),
                    "Grid dimensions must be exactly two integers: [rows] [cols]");
        }

        int rows = parseIntLiteral(dimensions[0], index + 1, rawLines.get(index), "Invalid row count");
        int cols = parseIntLiteral(dimensions[1], index + 1, rawLines.get(index), "Invalid column count");
        if (rows <= 0 || cols <= 0) {
            throw new ParseException(index + 1, rawLines.get(index),
                    "Grid dimensions must be positive integers");
        }
        index++;

        int siloCount = rows * cols;
        List<ParsedProgram> siloPrograms = new ArrayList<>(siloCount);

        for (int siloIndex = 0; siloIndex < siloCount; siloIndex++) {
            List<String> siloLines = new ArrayList<>();

            boolean sawEnd = false;
            while (index < rawLines.size()) {
                String line = rawLines.get(index).trim();
                if ("END".equals(line)) {
                    sawEnd = true;
                    index++;
                    break;
                }

                siloLines.add(rawLines.get(index));
                index++;
            }

            if (!sawEnd) {
                throw new ParseException(rawLines.size(), "",
                        "Missing END for silo program at index " + siloIndex);
            }

            siloPrograms.add(parse(siloLines));
        }

        // The grid-closing END after all silos is expected but not always present.
        // Consume it if present, otherwise continue directly to stream parsing.
        index = skipEmptyLines(rawLines, index);
        if (index < rawLines.size() && "END".equals(rawLines.get(index).trim())) {
            index++;
        }

        List<Factory.StreamSpec> streams = new ArrayList<>();

        while (index < rawLines.size()) {
            index = skipEmptyLines(rawLines, index);
            if (index >= rawLines.size()) {
                break;
            }

            String header = rawLines.get(index).trim();
            if ("END".equals(header)) {
                return new Factory(title, instructions, rows, cols, siloPrograms, streams);
            }

            Factory.StreamKind kind = parseStreamKind(header, index + 1, rawLines.get(index));
            String streamName = header;
            index++;

            index = skipEmptyLines(rawLines, index);
            if (index >= rawLines.size()) {
                throw new ParseException(rawLines.size(), "", "Missing stream coordinate line");
            }

            String coordinateLine = rawLines.get(index).trim();
            String[] coordinateTokens = normalizeCoordinateTokens(coordinateLine, index + 1, rawLines.get(index));

            int row = parseIntLiteral(coordinateTokens[0], index + 1, rawLines.get(index),
                    "Invalid stream row coordinate");
            int col = parseIntLiteral(coordinateTokens[1], index + 1, rawLines.get(index),
                    "Invalid stream column coordinate");
            index++;

            List<Integer> values = new ArrayList<>();
            boolean streamEnded = false;
            while (index < rawLines.size()) {
                String valueLine = rawLines.get(index).trim();
                if (valueLine.isEmpty()) {
                    index++;
                    continue;
                }

                if ("END".equals(valueLine)) {
                    streamEnded = true;
                    index++;
                    break;
                }

                int value = parseIntLiteral(valueLine, index + 1, rawLines.get(index),
                        "Stream values must be integers");
                values.add(value);
                index++;
            }

            if (!streamEnded) {
                throw new ParseException(rawLines.size(), "",
                        "Missing END after stream block: " + streamName);
            }

            streams.add(new Factory.StreamSpec(kind, streamName, row, col, values));
        }

        throw new ParseException(rawLines.size(), "", "Missing final END of puzzle file");
    }

    // Parses one instruction line into a Command object.
    private Command parseInstruction(String line, int lineNumber, String originalLine) {
        String[] tokens = line.split("\\s+");
        String op = tokens[0];

        return switch (op) {
            case "NOOP" -> {
                requireArity(tokens, 1, lineNumber, originalLine);
                yield new Command.NOOP();
            }

            case "SWAP" -> {
                requireArity(tokens, 1, lineNumber, originalLine);
                yield new Command.SWAP();
            }

            case "SAVE" -> {
                requireArity(tokens, 1, lineNumber, originalLine);
                yield new Command.SAVE();
            }

            case "NEGATE" -> {
                requireArity(tokens, 1, lineNumber, originalLine);
                yield new Command.NEGATE();
            }

            case "MOVE" -> {
                requireArity(tokens, 3, lineNumber, originalLine);
                Command.Src src = parseSrc(tokens[1], lineNumber, originalLine);
                Command.Dst dst = parseDst(tokens[2], lineNumber, originalLine);
                yield new Command.MOVE(src, dst);
            }

            case "ADD" -> {
                requireArity(tokens, 2, lineNumber, originalLine);
                yield new Command.ADD(parseSrc(tokens[1], lineNumber, originalLine));
            }

            case "SUB" -> {
                requireArity(tokens, 2, lineNumber, originalLine);
                yield new Command.SUB(parseSrc(tokens[1], lineNumber, originalLine));
            }

            case "JRO" -> {
                requireArity(tokens, 2, lineNumber, originalLine);
                yield new Command.JRO(parseSrc(tokens[1], lineNumber, originalLine));
            }

            case "JUMP" -> {
                requireArity(tokens, 2, lineNumber, originalLine);
                yield new Command.JUMP(parseLabelReference(tokens[1], lineNumber, originalLine));
            }

            case "JEZ" -> {
                requireArity(tokens, 2, lineNumber, originalLine);
                yield new Command.JEZ(parseLabelReference(tokens[1], lineNumber, originalLine));
            }

            case "JNZ" -> {
                requireArity(tokens, 2, lineNumber, originalLine);
                yield new Command.JNZ(parseLabelReference(tokens[1], lineNumber, originalLine));
            }

            case "JGZ" -> {
                requireArity(tokens, 2, lineNumber, originalLine);
                yield new Command.JGZ(parseLabelReference(tokens[1], lineNumber, originalLine));
            }

            case "JLZ" -> {
                requireArity(tokens, 2, lineNumber, originalLine);
                yield new Command.JLZ(parseLabelReference(tokens[1], lineNumber, originalLine));
            }

            case "SLEEP" -> {
                requireArity(tokens, 2, lineNumber, originalLine);
                int seconds = parseIntLiteral(tokens[1], lineNumber, originalLine,
                        "SLEEP expects an integer literal");
                yield new Command.SLEEP(seconds);
            }

            default -> throw new ParseException(lineNumber, originalLine, "Unknown instruction: " + op);
        };
    }

    //Quick way to skip
    private int skipEmptyLines(List<String> lines, int startIndex) {
        int index = startIndex;
        while (index < lines.size() && lines.get(index).trim().isEmpty()) {
            index++;
        }
        return index;
    }

    //Differenciate between input && output
    private Factory.StreamKind parseStreamKind(String header, int lineNumber, String originalLine) {
        if ("INPUT".equals(header) || header.startsWith("INPUT.")) {
            return Factory.StreamKind.INPUT;
        }
        if ("OUTPUT".equals(header) || header.startsWith("OUTPUT.")) {
            return Factory.StreamKind.OUTPUT;
        }

        throw new ParseException(lineNumber, originalLine,
                "Expected INPUT(.NAME) or OUTPUT(.NAME), got: " + header);
    }

    // Throws ParseException if token count doesn't match expected.
    private void requireArity(String[] tokens, int expected, int lineNumber, String originalLine) {
        if (tokens.length != expected) {
            throw new ParseException(lineNumber, originalLine,
                    "Expected " + expected + " token(s), got " + tokens.length);
        }
    }

    // Parses a source operand: register, port, or integer literal.
    private Command.Src parseSrc(String token, int lineNumber, String originalLine) {
        Command.ReadableRegister register = parseReadableRegister(token);
        if (register != null) {
            return new Command.Src.RegisterRef(register);
        }

        Command.Port port = parsePort(token);
        if (port != null) {
            return new Command.Src.PortRef(port);
        }

        if (isIntegerLiteral(token)) {
            return new Command.Src.Literal(parseIntLiteral(token, lineNumber, originalLine,
                    "Invalid integer literal for source operand"));
        }

        throw new ParseException(lineNumber, originalLine, "Invalid source operand: " + token);
    }

    // Parses a destination operand: register or port. BAK as direct destination is rejected.
    private Command.Dst parseDst(String token, int lineNumber, String originalLine) {
        Command.WritableRegister register = parseWritableRegister(token);
        if (register != null) {
            return new Command.Dst.RegisterRef(register);
        }

        Command.Port port = parsePort(token);
        if (port != null) {
            return new Command.Dst.PortRef(port);
        }

        if ("BAK".equals(token)) {
            throw new ParseException(lineNumber, originalLine,
                    "BAK cannot be a direct destination. Use SAVE or SWAP.");
        }

        throw new ParseException(lineNumber, originalLine, "Invalid destination operand: " + token);
    }

    // Validates and returns a label name used in a jump instruction.
    private String parseLabelReference(String token, int lineNumber, String originalLine) {
        if (!LABEL_PATTERN.matcher(token).matches()) {
            throw new ParseException(lineNumber, originalLine, "Invalid label reference: " + token);
        }
        return token;
    }

    // Strips colons from a :LABEL: line and validates the name.
    private String parseLabelDefinition(String line, int lineNumber, String originalLine) {
        String label = line.substring(1, line.length() - 1);
        if (!LABEL_PATTERN.matcher(label).matches()) {
            throw new ParseException(lineNumber, originalLine, "Invalid label declaration: " + line);
        }
        return label;
    }

    // Returns true if the line is a label declaration like :LOOP:.
    private boolean isLabel(String line) {
        return line.length() >= 3 && line.startsWith(":") && line.endsWith(":");
    }

    // Removes everything from ';' to end of line.
    private String stripComment(String line) {
        int commentStart = line.indexOf(';');
        if (commentStart >= 0) {
            return line.substring(0, commentStart);
        }
        return line;
    }

    // Returns the ReadableRegister for the token, or null if not a register.
    private Command.ReadableRegister parseReadableRegister(String token) {
        try {
            return Command.ReadableRegister.valueOf(token);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    // Returns the WritableRegister for the token, or null if not a register.
    private Command.WritableRegister parseWritableRegister(String token) {
        try {
            return Command.WritableRegister.valueOf(token);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    // Returns the Port for the token, or null if not a port.
    private Command.Port parsePort(String token) {
        try {
            return Command.Port.valueOf(token);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    // Returns true if the token is a valid integer literal (with optional leading minus).
    private boolean isIntegerLiteral(String token) {
        if (token.isEmpty()) {
            return false;
        }
        int start = token.charAt(0) == '-' ? 1 : 0;
        if (start == token.length()) {
            return false;
        }
        for (int i = start; i < token.length(); i++) {
            if (!Character.isDigit(token.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    // Parses an integer token or throws ParseException.
    private int parseIntLiteral(String token, int lineNumber, String originalLine, String errorMessage) {
        try {
            return Integer.parseInt(token);
        } catch (NumberFormatException ex) {
            throw new ParseException(lineNumber, originalLine, errorMessage + ": " + token);
        }
    }
}