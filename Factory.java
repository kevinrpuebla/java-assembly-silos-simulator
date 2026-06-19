import java.util.List;
import java.util.Objects;

// Immutable model of a full puzzle: title, grid, silo programs, and streams.
public final class Factory {
    public static final int MAX_ROWS = 3;
    public static final int MAX_COLS = 4;
    public static final int MAX_STREAM_VALUES = 40;

    private final String title;
    private final List<String> instructions;
    private final int rows;
    private final int cols;
    private final List<Parser.ParsedProgram> siloPrograms;
    private final List<StreamSpec> streams;

    // One external stream attached to the grid boundary (input or output).
    public record StreamSpec(StreamKind kind, String name, int row, int col, List<Integer> values) {
        public StreamSpec {
            Objects.requireNonNull(kind, "kind cannot be null");
            Objects.requireNonNull(name, "name cannot be null");
            Objects.requireNonNull(values, "values cannot be null");
            values = List.copyOf(values);

            if (values.size() > MAX_STREAM_VALUES) {
                throw new IllegalArgumentException(
                        "Stream '" + name + "' has too many values: " + values.size() +
                                " (max " + MAX_STREAM_VALUES + ")");
            }
        }
    }

    // Whether a stream supplies values (INPUT) or records values (OUTPUT).
    public enum StreamKind {
        INPUT,
        OUTPUT
    }

    // Constructs the puzzle model. Validates grid size, program count, and stream coordinates.
    public Factory(
            String title,
            List<String> instructions,
            int rows,
            int cols,
            List<Parser.ParsedProgram> siloPrograms,
            List<StreamSpec> streams
    ) {
        this.title = Objects.requireNonNull(title, "title cannot be null");
        this.instructions = List.copyOf(Objects.requireNonNull(instructions, "instructions cannot be null"));
        this.rows = rows;
        this.cols = cols;
        this.siloPrograms = List.copyOf(Objects.requireNonNull(siloPrograms, "siloPrograms cannot be null"));
        this.streams = List.copyOf(Objects.requireNonNull(streams, "streams cannot be null"));

        validateGridSize();
        validateProgramCount();
        validateStreams();
    }

    public String title() {
        return title;
    }

    public List<String> instructions() {
        return instructions;
    }

    public int rows() {
        return rows;
    }

    public int cols() {
        return cols;
    }

    public List<Parser.ParsedProgram> siloPrograms() {
        return siloPrograms;
    }

    public List<StreamSpec> streams() {
        return streams;
    }

    // Returns the parsed program for the silo at the given grid position.
    public Parser.ParsedProgram programAt(int row, int col) {
        if (row < 0 || row >= rows || col < 0 || col >= cols) {
            throw new IndexOutOfBoundsException("Invalid silo position: (" + row + ", " + col + ")");
        }

        int index = row * cols + col;
        return siloPrograms.get(index);
    }

    //Validation of the grid
    private void validateGridSize() {
        if (rows <= 0 || rows > MAX_ROWS) {
            throw new IllegalArgumentException("rows must be in range 1.." + MAX_ROWS + ": " + rows);
        }
        if (cols <= 0 || cols > MAX_COLS) {
            throw new IllegalArgumentException("cols must be in range 1.." + MAX_COLS + ": " + cols);
        }
    }

    //Good for debugging and runtime execution
    private void validateProgramCount() {
        int expected = rows * cols;
        if (siloPrograms.size() != expected) {
            throw new IllegalArgumentException(
                    "Expected " + expected + " silo programs, got " + siloPrograms.size());
        }
    }

    private void validateStreams() {
        for (StreamSpec stream : streams) {
            validateBoundaryCoordinate(stream);
        }
    }

    //Good for GUI style
    private void validateBoundaryCoordinate(StreamSpec stream) {
        boolean rowOut = stream.row() < 0 || stream.row() >= rows;
        boolean colOut = stream.col() < 0 || stream.col() >= cols;

        // Exactly one coordinate must be out of bounds for a valid boundary stream.
        if (rowOut == colOut) {
            throw new IllegalArgumentException(
                    "Stream '" + stream.name() + "' must have exactly one out-of-bounds coordinate: (" +
                            stream.row() + ", " + stream.col() + ")");
        }
    }
}
