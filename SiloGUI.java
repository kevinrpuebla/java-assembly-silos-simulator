import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Polygon;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Font;
import javafx.stage.Stage;
import javafx.util.Duration;
import javafx.scene.control.TextField;

// Grid-based retro UI: black background, white bordered boxes, and shape controls.
public final class SiloGUI extends Application {
    private static final double BASE_WIDTH = 1400;
    private static final double BASE_HEIGHT = 850;

    private static final String BG_BLACK = "-fx-background-color: black;";
    private static final String BORDER_WHITE = "-fx-border-color: white; -fx-border-width: 1;";
    private static final String WHITE_TEXT = "-fx-text-fill: white;";
    private static final String MONO = "Consolas";

    //Classes being used for stored methods
    private Factory factory;
    private Simulator simulator;
    private TextField delayField;

    //Lists catered to bookkeeping
    private final List<SiloCellView> siloCells = new ArrayList<>();
    private final List<StreamRowLabels> inputRowLabels = new ArrayList<>();
    private final List<StreamRowLabels> outputRowLabels = new ArrayList<>();
    private final java.util.Map<String, Label> channelLabels = new java.util.HashMap<>();
    private final java.util.Map<String, Label> boundaryTransferLabels = new java.util.HashMap<>();

    private record StreamRowLabels(Label actualLabel, Label expectedLabel) {}

    //Labels
    private Label statusLabel;
    private Label tickLabel;

    //Time restraints/handles
    private Timeline timeline;
    private int tickCount;

    @Override
    public void start(Stage stage) throws Exception {
        List<String> args = getParameters().getRaw();
        if (args.isEmpty()) {
            throw new IllegalArgumentException(
                    "Missing puzzle file argument. Usage: SiloGUI <path-to-puzzle-file>");
        }

        factory = loadFactory(args.get(0));
        simulator = new Simulator(factory);

        Label title = monoLabel("- " + factory.title().toUpperCase() + " -", 20);
        title.setAlignment(Pos.CENTER);
        title.setMaxWidth(Double.MAX_VALUE);

        statusLabel = monoLabel("MODE: IDLE", 14);
        tickLabel = monoLabel("TICKS: 0", 14);

        VBox topBar = new VBox(4, title, centered(statusLabel), centered(tickLabel));

        VBox leftPanel = buildLeftPanel();
        GridPane gridView = buildGridView();

        HBox centerRow = new HBox(20, leftPanel, gridView);
        HBox.setHgrow(gridView, Priority.ALWAYS);

        HBox controls = buildControls();
        controls.setPadding(new Insets(10, 0, 0, 0));

        VBox content = new VBox(10, topBar, centerRow, controls);
        content.setAlignment(Pos.TOP_LEFT);
        content.setPadding(new Insets(16));
        content.setStyle(BG_BLACK);

        StackPane root = new StackPane(content);
        root.setStyle(BG_BLACK);
        StackPane.setAlignment(content, Pos.CENTER);

        Scene scene = new Scene(root, BASE_WIDTH, BASE_HEIGHT, Color.BLACK);
        stage.setScene(scene);
        stage.setTitle("Assembly Silos");
        stage.setOnCloseRequest(event -> simulator.close());

        bindAutoScale(scene, content);

        updateView();
        stage.show();
    }

    /**
     * Automatically scales the given content node to fit within the scene while
     * preserving given ratio. Keeps threshold
     * @param scene   the JavaFX scene whose size is used as the available area
     * @param content the root UI container to be scaled to fit the scene
     */
    private void bindAutoScale(Scene scene, Region content) {
        Runnable updateScale = () -> {
            content.applyCss();
            content.layout();

            double contentWidth = content.prefWidth(-1);
            double contentHeight = content.prefHeight(-1);
            if (contentWidth <= 0 || contentHeight <= 0) {
                return;
            }

            double availableWidth = Math.max(scene.getWidth() - 24, 1);
            double availableHeight = Math.max(scene.getHeight() - 24, 1);

            double sx = availableWidth / contentWidth;
            double sy = availableHeight / contentHeight;
            double scale = Math.min(sx, sy);

            // Avoid scaling up beyond natural size.
            if (scale > 1.0) {
                scale = 1.0;
            }

            // Keep the UI usable even at very small sizes.
            if (scale < 0.35) {
                scale = 0.35;
            }

            content.setScaleX(scale);
            content.setScaleY(scale);
        };

        scene.widthProperty().addListener((obs, oldVal, newVal) -> updateScale.run());
        scene.heightProperty().addListener((obs, oldVal, newVal) -> updateScale.run());
        updateScale.run();
    }

    /**
     * Builds the left-side panel of the UI, which contains:
     * -The goal/instructions text loaded from the puzzle file
     * -The input and output stream columns
     *
     * @return a VBox containing the goals section and stream display
     */
    private VBox buildLeftPanel() {
        VBox leftPanel = new VBox(14);
        leftPanel.setPrefWidth(380);

        // Goal text box
        VBox goals = new VBox(2);
        goals.setStyle(BG_BLACK + BORDER_WHITE + " -fx-padding: 8;");
        for (String line : factory.instructions()) {
            goals.getChildren().add(monoLabel("> " + line.toUpperCase(), 14));
        }

        // Stream columns
        HBox streamsRow = new HBox(12);
        streamsRow.setAlignment(Pos.TOP_LEFT);
        streamsRow.getChildren().addAll(buildStreamColumns());

        leftPanel.getChildren().addAll(goals, streamsRow);
        return leftPanel;
    }

    /**
     * Constructs the visual columns for all input and output streams defined in the
     * factory. Each stream is displayed as a vertical column
     * Also initializes label tracking lists used for dynamic updates during execution.
     * @return a list of VBox nodes, each representing a stream column
     */
    private List<VBox> buildStreamColumns() {
        List<VBox> columns = new ArrayList<>();

        int inputIndex = 0;
        int outputIndex = 0;
        List<Simulator.InputStreamState> inputs = simulator.inputStreams();
        List<Simulator.OutputStreamState> outputs = simulator.outputStreams();

        for (Factory.StreamSpec spec : factory.streams()) {
            VBox column = new VBox(2);
            column.setStyle(BG_BLACK + BORDER_WHITE + " -fx-padding: 4;");
            column.setPrefWidth(spec.kind() == Factory.StreamKind.INPUT ? 130 :
                    130);

            Label header = monoLabel(spec.name().toUpperCase(), 14);
            column.getChildren().add(header);

            if (spec.kind() == Factory.StreamKind.INPUT) {
                Simulator.InputStreamState inputState = inputs.get(inputIndex++);

                Label subHeader = monoLabel("IN", 12);
                column.getChildren().add(subHeader);

                for (int i = 0; i < inputState.values().size(); i++) {
                    Label valueLabel = monoLabel("", 14);
                    inputRowLabels.add(new StreamRowLabels(valueLabel, null));
                    column.getChildren().add(valueLabel);
                }
            } else {
                Simulator.OutputStreamState outputState = outputs.get(outputIndex++);

                Label subHeader = monoLabel("OUT  EXP", 12);
                column.getChildren().add(subHeader);

                int count = Math.max(outputState.expected().size(), 1);
                for (int i = 0; i < count; i++) {
                    Label actualLabel = monoLabel("...", 14);
                    actualLabel.setMinWidth(40);

                    Label expectedLabel = monoLabel(String.valueOf(outputState.expected().get(i)), 14);
                    expectedLabel.setMinWidth(40);

                    HBox row = new HBox(8, actualLabel, expectedLabel);
                    row.setAlignment(Pos.CENTER_LEFT);

                    outputRowLabels.add(new StreamRowLabels(actualLabel, expectedLabel));
                    column.getChildren().add(row);
                }
            }

            columns.add(column);
        }

        return columns;
    }

    /**
     * Retrieves the delay value (in milliseconds) entered by the user in the delay
     * text field. Ensures the value is valid else 1000
     * @return a non-negative delay value in milliseconds
     */
    private int getDelayMillis() {
        try {
            int value = Integer.parseInt(delayField.getText().trim());
            if (value < 0) {
                delayField.setText("1000");
                return 1000;
            }
            return value;
        } catch (NumberFormatException ex) {
            delayField.setText("1000");
            return 1000;
        }
    }
    //Helper Method for buildGridView (underneath)

    /**
     * Used to map UI labels to specific inter-silo communication channels by
     * creating unique keys
     * @param fromRow src silo row
     * @param fromCol src silo column
     * @param toRow   dest silo row
     * @param toCol   dest silo column
     * @return a string key identifying the channel (e.g., "0,1->0,2")
     */
    private String channelKey(int fromRow, int fromCol, int toRow, int toCol) {
        return fromRow + "," + fromCol + "->" + toRow + "," + toCol;
    }

    /**
     * Create a unique key for a boundary stream location based on its type and
     * position.
     * Used to associate UI labels with specific input/output stream endpoints.
     * @param spec the stream specification
     * @return a string key identifying the stream boundary
     */
    private String boundaryKey(Factory.StreamSpec spec) {
        return spec.kind().name() + ":" + spec.row() + ":" + spec.col();
    }

    /**
     * Generates a unique key for a stream transfer event based on its type and position.
     * Used to look up UI elements that display active boundary transfers.
     * @param transfer the stream transfer view
     * @return a string key identifying the transfer location
     */
    private String boundaryKey(Simulator.StreamTransferView transfer) {
        return transfer.kind().name() + ":" + transfer.row() + ":" + transfer.col();
    }

    /**
     * Determines if a given visual grid boundary cell corresponds to a stream endpoint.
     * Maps a UI grid position to the appropriate steamSpec (if exist)
     * @param totalRows total number of rows in the visual grid (including borders)
     * @param totalCols total number of columns in the visual grid (including borders)
     * @param tr target row in the visual grid
     * @param tc target column in the visual grid
     * @return the matching stream specification, or null if none exists at that position
     */
    private Factory.StreamSpec findStreamAtBoundaryCell(int totalRows, int totalCols, int tr, int tc) {
        int visualRows = factory.rows() * 2 - 1;
        int visualCols = factory.cols() * 2 - 1;

        for (Factory.StreamSpec spec : factory.streams()) {
            int targetTr;
            int targetTc;

            if (spec.row() < 0) {
                targetTr = 0;
                targetTc = 1 + spec.col() * 2;
            } else if (spec.row() >= factory.rows()) {
                targetTr = totalRows - 1;
                targetTc = 1 + spec.col() * 2;
            } else if (spec.col() < 0) {
                targetTr = 1 + spec.row() * 2;
                targetTc = 0;
            } else if (spec.col() >= factory.cols()) {
                targetTr = 1 + spec.row() * 2;
                targetTc = totalCols - 1;
            } else {
                continue;
            }

            if (targetTr == tr && targetTc == tc) {
                return spec;
            }
        }

        return null;
    }

    /**
     * Builds the full grid visualization of the silo network, including:
     * -Silo cells at grid positions
     * -Horizontal and vertical channel gaps between silos
     * -Boundary stream connection indicators around the grid edges
     * -handoffs
     * @return a GridPane representing the full simulation layout
     */
    private GridPane buildGridView() {
        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);
        grid.setAlignment(Pos.CENTER_LEFT);

        int visualRows = factory.rows() * 2 - 1;
        int visualCols = factory.cols() * 2 - 1;

        int totalRows = visualRows + 2;
        int totalCols = visualCols + 2;

        for (int tr = 0; tr < totalRows; tr++) {
            for (int tc = 0; tc < totalCols; tc++) {
                // Boundary row/column around the grid for external stream transfer display.
                if (tr == 0 || tc == 0 || tr == totalRows - 1 || tc == totalCols - 1) {
                    Factory.StreamSpec boundaryStream = findStreamAtBoundaryCell(totalRows, totalCols, tr, tc);
                    if (boundaryStream != null) {
                        Label transferLabel = monoLabel("", 14);
                        String arrowText;

                        if (boundaryStream.row() < 0) {
                            arrowText = "v";
                        } else if (boundaryStream.row() >= factory.rows()) {
                            arrowText = "v";
                        } else if (boundaryStream.col() < 0) {
                            arrowText = ">";
                        } else {
                            arrowText = "<";
                        }

                        Label arrow = monoLabel(arrowText, 18);
                        VBox edgeBox = new VBox(2, transferLabel, centered(arrow));
                        edgeBox.setAlignment(Pos.CENTER);

                        boundaryTransferLabels.put(boundaryKey(boundaryStream), transferLabel);
                        grid.add(centered(edgeBox), tc, tr);
                    }
                    continue;
                }

                int vr = tr - 1;
                int vc = tc - 1;

                if (vr % 2 == 0 && vc % 2 == 0) {
                    int row = vr / 2;
                    int col = vc / 2;
                    SiloCellView view = createSiloCell(row, col);
                    siloCells.add(view);
                    grid.add(view.root(), tc, tr);

                } else if (vr % 2 == 0) {
                    int row = vr / 2;
                    int leftCol = vc / 2;
                    int rightCol = leftCol + 1;

                    Label transfer = monoLabel("", 14);
                    Label arrow = monoLabel("=>", 18);
                    arrow.setMinWidth(24);
                    arrow.setAlignment(Pos.CENTER);

                    VBox gapBox = new VBox(2, transfer, centered(arrow));
                    gapBox.setAlignment(Pos.CENTER);
                    gapBox.setMinWidth(40);

                    channelLabels.put(channelKey(row, leftCol, row, rightCol), transfer);
                    grid.add(centered(gapBox), tc, tr);

                } else if (vc % 2 == 0) {
                    int topRow = vr / 2;
                    int bottomRow = topRow + 1;
                    int col = vc / 2;

                    Label arrow = monoLabel("v", 18);
                    arrow.setMinWidth(24);
                    arrow.setAlignment(Pos.CENTER);

                    Label transfer = monoLabel("", 14);

                    VBox gapBox = new VBox(2, centered(arrow), transfer);
                    gapBox.setAlignment(Pos.CENTER);
                    gapBox.setMinHeight(40);

                    channelLabels.put(channelKey(topRow, col, bottomRow, col), transfer);
                    grid.add(centered(gapBox), tc, tr);
                }
            }
        }

        return grid;
    }

    /**
     * Creates the visual representation of a single silo
     * @param row the silo's row in the grid
     * @param col the silo's column in the grid
     * @return a SiloCellView containing UI elements for the silo
     */
    private SiloCellView createSiloCell(int row, int col) {
        VBox instructionLines = new VBox(1);
        instructionLines.setPadding(new Insets(6));
        instructionLines.setStyle(BG_BLACK + BORDER_WHITE);
        instructionLines.setPrefSize(240, 210);

        VBox stats = new VBox(8);
        stats.setPadding(new Insets(6));
        stats.setStyle(BG_BLACK + BORDER_WHITE);
        stats.setPrefWidth(78);

        Label acc = monoLabel("ACC\n0", 13);
        Label bak = monoLabel("BAK\n<0>", 13);
        stats.getChildren().addAll(acc, bak);

        HBox rowBox = new HBox(0, instructionLines, stats);
        rowBox.setStyle(BG_BLACK + BORDER_WHITE);

        return new SiloCellView(row, col, rowBox, instructionLines, acc, bak);
    }

    /**
     * Builds the control panel containing user interaction buttons and delay input:
     * - STOP: resets the simulation
     * - STEP: executes a single tick
     * - PLAY: runs continuously using user-defined delay (exp val in GUI)
     * - FAST: runs with a predefined fast delay
     * - Delay input field for customizing execution speed
     * @return an HBox containing all control elements
     */
    private HBox buildControls() {
        HBox controls = new HBox(14);
        controls.setAlignment(Pos.CENTER_LEFT);

        StackPane stop = makeControlTile("STOP", squareIcon());
        StackPane step = makeControlTile("STEP", stepIcon());
        StackPane play = makeControlTile("PLAY", playIcon());
        StackPane fast = makeControlTile("FAST", fastIcon());

        Label delayLabel = monoLabel("DELAY (ms)", 13);

        delayField = new TextField("1000");
        delayField.setPrefWidth(90);
        delayField.setStyle(
                "-fx-background-color: black;" +
                        "-fx-text-fill: white;" +
                        "-fx-border-color: white;" +
                        "-fx-border-width: 1;" +
                        "-fx-font-family: Consolas;" //Geeks4Geeks lookup
                // right here
        );

        VBox delayBox = new VBox(4, delayLabel, delayField);
        delayBox.setAlignment(Pos.CENTER_LEFT);

        stop.setOnMouseClicked(event -> stopAndReset());

        step.setOnMouseClicked(event -> {
            stopTimeline();
            statusLabel.setText("MODE: STEP");
            tickOnce();
        });

        play.setOnMouseClicked(event -> startTimeline(getDelayMillis()));

        // optional shortcut preset
        fast.setOnMouseClicked(event -> startTimeline(130));

        controls.getChildren().addAll(stop, step, play, fast, delayBox);
        return controls;
    }

    /**
     * Creates a styled control button tile with an icon and label.
     * @param text the label displayed under the icon
     * @param icon the graphical icon representing the action
     * @return a StackPane representing the control tile
     */
    private StackPane makeControlTile(String text, Region icon) {
        Rectangle border = new Rectangle(94, 72);
        border.setFill(Color.BLACK);
        border.setStroke(Color.WHITE);
        border.setStrokeWidth(1.2);

        Label label = monoLabel(text, 13);
        VBox content = new VBox(4, icon, label);
        content.setAlignment(Pos.CENTER);

        StackPane tile = new StackPane(border, content);
        tile.setStyle(BG_BLACK);
        return tile;
    }

    private Region squareIcon() {
        Rectangle square = new Rectangle(18, 18, Color.WHITE);
        StackPane icon = new StackPane(square);
        icon.setMinSize(24, 24);
        return icon;
    }

    private Region playIcon() {
        Polygon triangle = new Polygon(0.0, 0.0, 0.0, 24.0, 22.0, 12.0);
        triangle.setFill(Color.WHITE);
        StackPane icon = new StackPane(triangle);
        icon.setMinSize(24, 24);
        return icon;
    }

    private Region stepIcon() {
        Polygon left = new Polygon(0.0, 0.0, 0.0, 24.0, 10.0, 12.0);
        left.setFill(Color.WHITE);
        Rectangle bar = new Rectangle(3, 24, Color.WHITE);
        HBox icon = new HBox(3, bar, left);
        icon.setAlignment(Pos.CENTER);
        icon.setMinSize(26, 24);
        return icon;
    }

    private Region fastIcon() {
        Polygon t1 = new Polygon(0.0, 0.0, 0.0, 24.0, 10.0, 12.0);
        Polygon t2 = new Polygon(0.0, 0.0, 0.0, 24.0, 10.0, 12.0);
        Polygon t3 = new Polygon(0.0, 0.0, 0.0, 24.0, 10.0, 12.0);
        t1.setFill(Color.WHITE);
        t2.setFill(Color.WHITE);
        t3.setFill(Color.WHITE);

        HBox arrows = new HBox(1, t1, t2, t3);
        arrows.setAlignment(Pos.CENTER);

        StackPane icon = new StackPane(arrows);
        icon.setMinSize(34, 24);
        return icon;
    }

    /**
     * Starts or restarts the simulation timeline with the specified delay between steps.
     *
     * @param millis delay between simulation steps in milliseconds
     */
    private void startTimeline(int millis) {
        if (timeline != null) {
            timeline.stop();
        }
        timeline = new Timeline(new KeyFrame(Duration.millis(millis), event -> tickOnce()));
        timeline.setCycleCount(Timeline.INDEFINITE);
        timeline.play();
        statusLabel.setText(millis < 200 ? "MODE: FAST" : "MODE: PLAY");
    }

    /**
     * Stops the currently running simulation timeline, if active.
     */
    private void stopTimeline() {
        if (timeline != null) {
            timeline.stop();
        }
    }

    /**
     * Stop then reset to initial state
     */
    private void stopAndReset() {
        stopTimeline();
        simulator.close();
        simulator = new Simulator(factory);
        tickCount = 0;
        statusLabel.setText("MODE: IDLE");
        updateView();
    }

    /**
     * Executes a single simulation step and updates the UI
     * && updates the status label if a global sleep occurs.
     */
    private void tickOnce() {
        Simulator.SimStep step = simulator.step();
        tickCount++;
        if (step.maxSleepSeconds() > 0) {
            statusLabel.setText("MODE: SLEEP " + step.maxSleepSeconds() + "s");
        }
        updateView();
    }

    /**
     * Refreshes all dynamic UI components
     */
    private void updateView() {
        tickLabel.setText("TICKS: " + tickCount);

        for (SiloCellView cell : siloCells) {
            updateSiloCell(cell);
        }

        updateStreamColumns();
        showTransfers();
        showBoundaryTransfers();
    }

    /**
     * Updates the display of values currently being transferred between silos
     */
    private void showTransfers() {
        for (Label label : channelLabels.values()) {
            label.setText("");
        }

        //Notice only active transfers are to be displayed
        for (Simulator.ChannelView channel : simulator.channelViews()) {
            String key = channelKey(
                    channel.fromRow(),
                    channel.fromCol(),
                    channel.toRow(),
                    channel.toCol()
            );

            Label label = channelLabels.get(key);

            //If statement for handling
            if (label != null && channel.active() && channel.valueInTransfer() != null) {
                label.setText(String.valueOf(channel.valueInTransfer()));
            }
        }
    }

    /**
     * Updates the display of values being transferred between silos and
     * external input/output streams @ grid boundaries.
     */
    private void showBoundaryTransfers() {
        for (Label label : boundaryTransferLabels.values()) {
            label.setText("");
        }

        for (Simulator.StreamTransferView transfer : simulator.streamTransferViews()) {
            Label label = boundaryTransferLabels.get(boundaryKey(transfer));
            if (label != null) {
                label.setText(String.valueOf(transfer.value()));
            }
        }
    }

    /**
     * Updates the visual state of a single silo cell
     * @param cell the silo cell view to update
     */
    private void updateSiloCell(SiloCellView cell) {
        Silo silo = simulator.silo(cell.row(), cell.col());
        int pc = silo.instructionIndex();

        cell.instructionsBox().getChildren().clear();
        List<Command> commands = silo.program().instructions();
        if (commands.isEmpty()) {
            cell.instructionsBox().getChildren().add(monoLabel("<EMPTY>", 13));
        } else {
            for (int i = 0; i < commands.size(); i++) {
                String marker = (i == pc) ? "> " : "  ";
                Label line = monoLabel(marker + formatCommand(commands.get(i)), 13);
                cell.instructionsBox().getChildren().add(line);
            }
        }

        cell.accLabel().setText("ACC\n" + silo.acc());
        cell.bakLabel().setText("BAK\n<" + silo.bak() + ">");
    }

    /**
     * Updates all stream columns in the UI:
     * - Input streams: highlights the next value to be read
     * - Output streams: displays produced values alongside expected values
     *   and highlights mismatches in RED (as Haugh requested)
     */
    private void updateStreamColumns() {
        int inputLabelIndex = 0;
        int outputLabelIndex = 0;
        int inputIndex = 0;
        int outputIndex = 0;

        List<Simulator.InputStreamState> inputs = simulator.inputStreams();
        List<Simulator.OutputStreamState> outputs = simulator.outputStreams();

        for (Factory.StreamSpec spec : factory.streams()) {
            if (spec.kind() == Factory.StreamKind.INPUT) {
                Simulator.InputStreamState inputState = inputs.get(inputIndex++);
                int next = inputState.position();

                for (int i = 0; i < inputState.values().size(); i++) {
                    StreamRowLabels rowLabels = inputRowLabels.get(inputLabelIndex++);
                    Label label = rowLabels.actualLabel();

                    String marker = (i == next) ? ">" : " ";
                    label.setText(marker + inputState.values().get(i));
                    label.setTextFill(Color.WHITE);
                }
            } else {
                Simulator.OutputStreamState outputState = outputs.get(outputIndex++);
                List<Integer> expected = outputState.expected();
                List<Integer> produced = outputState.produced();

                int count = Math.max(expected.size(), 1);
                for (int i = 0; i < count; i++) {
                    StreamRowLabels rowLabels = outputRowLabels.get(outputLabelIndex++);
                    Label actualLabel = rowLabels.actualLabel();
                    Label expectedLabel = rowLabels.expectedLabel();

                    expectedLabel.setText(String.valueOf(expected.get(i)));
                    expectedLabel.setTextFill(Color.WHITE);

                    if (i < produced.size()) {
                        int actual = produced.get(i);
                        int exp = expected.get(i);

                        actualLabel.setText(String.valueOf(actual));

                        if (actual != exp) {
                            actualLabel.setTextFill(Color.RED);
                        } else {
                            actualLabel.setTextFill(Color.WHITE);
                        }
                    } else {
                        actualLabel.setText("...");
                        actualLabel.setTextFill(Color.WHITE);
                    }
                }
            }
        }
    }

    /**
     * Converts a Command object into its display string representation
     * for rendering in the UI.
     * @param command the command to format
     * @return a string version of the command
     */
    private String formatCommand(Command command) {
        if (command instanceof Command.NOOP) return "NOOP";
        if (command instanceof Command.SWAP) return "SWAP";
        if (command instanceof Command.SAVE) return "SAVE";
        if (command instanceof Command.NEGATE) return "NEGATE";
        if (command instanceof Command.MOVE move) return "MOVE " + srcText(move.src()) + " " + dstText(move.dst());
        if (command instanceof Command.ADD add) return "ADD " + srcText(add.src());
        if (command instanceof Command.SUB sub) return "SUB " + srcText(sub.src());
        if (command instanceof Command.JUMP jump) return "JMP " + jump.label();
        if (command instanceof Command.JEZ jez) return "JEZ " + jez.label();
        if (command instanceof Command.JNZ jnz) return "JNZ " + jnz.label();
        if (command instanceof Command.JGZ jgz) return "JGZ " + jgz.label();
        if (command instanceof Command.JLZ jlz) return "JLZ " + jlz.label();
        if (command instanceof Command.JRO jro) return "JRO " + srcText(jro.offset());
        if (command instanceof Command.SLEEP sleep) return "SLP " + sleep.seconds();
        return command.toString();
    }

    private String srcText(Command.Src src) {
        if (src instanceof Command.Src.Literal lit) return String.valueOf(lit.value());
        if (src instanceof Command.Src.RegisterRef reg) return reg.register().name();
        if (src instanceof Command.Src.PortRef port) return port.port().name();
        return "?";
    }

    private String dstText(Command.Dst dst) {
        if (dst instanceof Command.Dst.RegisterRef reg) return reg.register().name();
        if (dst instanceof Command.Dst.PortRef port) return port.port().name();
        return "?";
    }

    /**
     * Loads and parses a puzzle file into a Factory object.
     * If the file is not found at the given path, attempts to load it outside
     *
     * @param path the file path provided by the user
     * @return a parsed Factory representing the puzzle
     * @throws IOException if the file cannot be found or read
     */
    private Factory loadFactory(String path) throws IOException {
        Path requested = Path.of(path);
        Path resolved = requested;

        if (!Files.exists(resolved)) {
            Path docsCandidate = Path.of("docs").resolve(path);
            if (Files.exists(docsCandidate)) {
                resolved = docsCandidate;
            } else {
                throw new IOException("Puzzle file not found: " + path +
                        " (also tried " + docsCandidate + ")");
            }
        }

        String text = Files.readString(resolved);
        Parser parser = new Parser();
        return parser.parseFactory(text);
    }

    /**
     * Creates a styled label using a monospaced font and white text color.
     * @param text label text
     * @param size font size
     * @return a styled Label node
     */
    private Label monoLabel(String text, int size) {
        Label label = new Label(text);
        label.setStyle(WHITE_TEXT);
        label.setTextFill(Color.WHITE);
        label.setFont(Font.font(MONO, size));
        return label;
    }

    /**
     * Wraps a node in a StackPane and centers it.
     * @param node the node to center
     * @return a StackPane containing the centered node
     */
    private StackPane centered(javafx.scene.Node node) {
        StackPane pane = new StackPane(node);
        pane.setAlignment(Pos.CENTER);
        return pane;
    }

    private record SiloCellView(
            int row,
            int col,
            HBox root,
            VBox instructionsBox,
            Label accLabel,
            Label bakLabel
    ) {}

    public static void main(String[] args) {
        launch(args);
    }
}
