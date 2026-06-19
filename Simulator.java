import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runs a full Assembly Silos puzzle by wiring a Factory into a grid of
 * concurrently executing Silos (instanciated)
 * Each silo runs on its own worker thread and is stepped in lock-step through
 * the step method. Neighbor communication is modeled with blocking
 * rendezvous channels, and boundary ports may be connected to input or output
 * streams defined by the puzzle file.
 * This class is also responsible for exposing read-only snapshot data used by
 * the GUI, such as active channel transfers, boundary stream transfers, and the
 * current input/output stream states.
 */

public final class Simulator implements AutoCloseable {
    // Rendezvous channel
    /**
     * Represents a blocking rendezvous channel between two neighboring silos.
     *
     * A writer does not complete immediately. Instead, the writer deposits a
     * value and blocks until a reader consumes it. After the reader takes
     * the value, the writer must retry once more to finish the handshake and
     * return the channel to the empty state.
     *
     * This mirrors port communication is a blocking rendezvous where both
     * sides must arrive before either can proceed.
     */
    static final class RendezvousChannel {
        private enum State { EMPTY, WRITE_PENDING, READ_CONSUMED }

        private State state = State.EMPTY;
        private int pendingValue;

        /**
         * Attempts to write a value into the channel.
         *
         * If the channel is empty, the value becomes pending and the writer remains
         * blocked. If the value has already been read, this call completes the rendezvous
         * and resets the channel to empty
         *
         * @param value the value being written
         * @return T if the full rendezvous has completed else false
         */
        synchronized boolean tryWrite(int value) {
            return switch (state) {
                case EMPTY -> {
                    state = State.WRITE_PENDING;
                    pendingValue = value;
                    yield false; // blocked: waiting for reader
                }
                case WRITE_PENDING -> false; // still waiting for reader
                case READ_CONSUMED -> {
                    state = State.EMPTY;
                    yield true; // rendezvous complete
                }
            };
        }

        /**
         * Attempts to read the currently pending value from the channel.
         * @return the pending value if a writer has already arrived, or
         * null if no value is available yet
         */
        synchronized Integer tryRead() {
            if (state == State.WRITE_PENDING) {
                int value = pendingValue;
                state = State.READ_CONSUMED;
                return value;
            }
            return null;
        }

        /**
         * Returns the value currently visible in the channel for GUI display.
         * @return the in-transfer value while a rendezvous is in progress
         */
        synchronized Integer visibleValue() {
            return (state == State.WRITE_PENDING || state == State.READ_CONSUMED)
                    ? pendingValue : null;
        }

        /**
         * Indicates whether this channel is currently in the middle of a rendezvous.
         *
         * @return T if a value is pending or has been consumed but not
         * fully acknowledged by the writer else F
         */
        synchronized boolean isActiveTransfer() {
            return state == State.WRITE_PENDING || state == State.READ_CONSUMED;
        }

        //Reset channel to empty state
        synchronized void reset() {
            state = State.EMPTY;
            pendingValue = 0;
        }
    }

    /**
     * Owns one persistent worker thread for a single silo.
     * The worker waits for step commands from the simulator, executes exactly one
     * call to portAdapter and then reports the result back through a result
     * queue.
     */
    private static final class SiloWorker {
        private static final int STEP_TOKEN = 1;
        private static final int STOP_TOKEN = -1;

        private final String name;
        private final Silo silo;
        private final Silo.PortAdapter adapter;
        private final ArrayBlockingQueue<Integer> commands = new ArrayBlockingQueue<>(1);
        private final ArrayBlockingQueue<Silo.StepResult> results = new ArrayBlockingQueue<>(1);
        private final Thread thread;
        private volatile RuntimeException failure;

        /**
         * Creates a worker for one silo and its port adapter.
         * @param name thread name used for debugging
         * @param silo the silo executed by this worker
         * @param adapter the port adapter connected to that silo
         */
        SiloWorker(String name, Silo silo, Silo.PortAdapter adapter) {
            this.name = name;
            this.silo = silo;
            this.adapter = adapter;
            this.thread = new Thread(this::runLoop, name);
            this.thread.setDaemon(true);
        }

        void start() {
            thread.start();
        }

        /**
         * Requests that this worker execute one simulation step.
         */
        void requestStep() {
            putCommand(STEP_TOKEN);
        }

        /**
         * Waits for the result of the most recently requested step.
         * @return the step result produced by the silo
         * @throws IllegalStateException if the worker thread failed during execution
         */
        Silo.StepResult awaitResult() {
            Silo.StepResult result = takeResult();
            if (failure != null) {
                throw new IllegalStateException("Worker failed: " + name, failure);
            }
            return result;
        }

        /**
         * Stops the worker thread and waits briefly for it to terminate.
         */
        void stopWorker() {
            putCommand(STOP_TOKEN);
            try {
                thread.join(2000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }

        /**
         * Main worker loop. Waits for commands, executes steps, and posts results.
         */
        private void runLoop() {
            try {
                while (true) {
                    int command = commands.take();
                    if (command == STOP_TOKEN) {
                        break;
                    }

                    Silo.StepResult result = silo.step(adapter);
                    results.put(result);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException ex) {
                failure = ex;
                try {
                    results.put(Silo.StepResult.noInstructions());
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private void putCommand(int command) {
            try {
                commands.put(command);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while sending command to " + name, ex);
            }
        }

        private Silo.StepResult takeResult() {
            try {
                return results.take();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for result from " + name, ex);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Stream state
    // -------------------------------------------------------------------------

    /**
     * Mutable runtime state for one input stream.
     * An input stream supplies values one at a time when a connected silo reads
     * from the corresponding boundary port. Each successful read consumes the next
     * unconsumed value in the stream.
     */
    public static final class InputStreamState {
        private final String name;
        private final List<Integer> values;
        private int position = 0;

        InputStreamState(String name, List<Integer> values) {
            this.name = name;
            this.values = List.copyOf(values);
        }

        /**
         * Returns and consumes the next available value from this input stream.
         *
         * @return the next value else null
         */
        synchronized Integer nextValue() {
            return (position < values.size()) ? values.get(position++) : null;
        }

        public String name() {
            return name;
        }

        /**
         * @return the index of the next value that will be consumed
         */
        public int position() {
            return position;
        }

        /**
         * @return an immutable view of this stream's full value list
         */
        public List<Integer> values() {
            return values;
        }
    }

    /**
     * Mutable runtime state for one output stream.
     * An output stream records values written to its connected boundary port and
     * keeps the produced sequence available for comparison against the expected
     * sequence loaded from the puzzle file.
     */
    public static final class OutputStreamState {
        private final String name;
        private final List<Integer> expected;
        private final List<Integer> produced = new ArrayList<>();

        OutputStreamState(String name, List<Integer> expected) {
            this.name = name;
            this.expected = List.copyOf(expected);
        }

        /**
         * Records one newly produced output value.
         * @param value the value written by a silo to this output stream
         */
        synchronized void record(int value) {
            produced.add(value);
        }

        /**
         * Checks whether all produced values currently match the expected output prefix.
         * @return T if every produced value so far matches the expected value
         * at the same position, else F
         */
        public synchronized boolean isCorrectSoFar() {
            for (int i = 0; i < produced.size(); i++) {
                if (i >= expected.size() || !produced.get(i).equals(expected.get(i))) {
                    return false;
                }
            }
            return true;
        }

        public String name() {
            return name;
        }

        /**
         * @return an immutable view of the expected output sequence
         */
        public List<Integer> expected() {
            return List.copyOf(expected);
        }

        /**
         * @return Values so far
         */
        public synchronized List<Integer> produced() {
            return List.copyOf(produced);
        }
    }

    // -------------------------------------------------------------------------
    // Step result
    // -------------------------------------------------------------------------

    /**
     * Summary of one simulator tick.
     * @param silosExecuted number of silos that completed an instruction
     * @param silosBlocked number of silos blocked on port communication
     * @param maxSleepSeconds longest sleep duration requested during this tick
     */
    public record SimStep(int silosExecuted, int silosBlocked, int maxSleepSeconds) {}

    /**
     * Immutable snapshot of one inter-silo channel for GUI rendering.
     * @param fromRow src silo row
     * @param fromCol src silo column
     * @param fromPort src port on the writing side
     * @param toRow dest silo row
     * @param toCol dest silo column
     * @param toPort dest port on the reading side
     * @param valueInTransfer value currently visible in the channel, else null
     * @param active whether the channel is currently in an active rendezvous
     */
    public record ChannelView(
            int fromRow,
            int fromCol,
            Command.Port fromPort,
            int toRow,
            int toCol,
            Command.Port toPort,
            Integer valueInTransfer,
            boolean active
    ) {}

    /**
     * Immutable snapshot of a boundary stream transfer for GUI rendering.
     * @param streamName display name of the stream
     * @param kind whether the stream is an input or output
     * @param row stream row coordinate from the puzzle file
     * @param col stream column coordinate from the puzzle file
     * @param value value moved during the most recent tick
     */
            public record StreamTransferView(
                String streamName,
                Factory.StreamKind kind,
                int row,
                int col,
                int value
            ) {}

    // -------------------------------------------------------------------------
    // Fields
    // -------------------------------------------------------------------------

    private final int rows;
    private final int cols;
    private final Silo[][] grid;
    private final Silo.PortAdapter[][] adapters;
    private final List<InputStreamState> inputStreams = new ArrayList<>();
    private final List<OutputStreamState> outputStreams = new ArrayList<>();
    private final List<ChannelViewRef> channelRefs = new ArrayList<>();
    private final Map<Object, StreamMeta> endpointMeta = new HashMap<>();
    private final ConcurrentHashMap<StreamMeta, Integer> currentStreamTransfers = new ConcurrentHashMap<>();
    private final List<SiloWorker> workers = new ArrayList<>();
    private boolean closed;

    // -------------------------------------------------------------------------
    // Construction
    // -------------------------------------------------------------------------

    /**
     * Builds a runnable simulator from a parsed puzzle description.
     * This creates all silos, wires neighboring silos together with rendezvous
     * channels, attaches boundary streams to edge ports, builds one port adapter per
     * silo, and starts one worker thread for each silo
     * @param factory the parsed puzzle definition to simulate
     */
    public Simulator(Factory factory) {
        rows = factory.rows();
        cols = factory.cols();
        grid = new Silo[rows][cols];
        adapters = new Silo.PortAdapter[rows][cols];

        // Create silos
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                grid[r][c] = new Silo(factory.programAt(r, c));
            }
        }

        // horizontal[r][c] is the channel between (r,c).RIGHT and (r,c+1).LEFT
        RendezvousChannel[][] horizontal = new RendezvousChannel[rows][Math.max(0, cols - 1)];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols - 1; c++) {
                horizontal[r][c] = new RendezvousChannel();
                channelRefs.add(new ChannelViewRef(
                        horizontal[r][c],
                        r, c, Command.Port.RIGHT,
                        r, c + 1, Command.Port.LEFT
                ));
            }
        }

        // vertical[r][c] is the channel between (r,c).DOWN and (r+1,c).UP
        RendezvousChannel[][] vertical = new RendezvousChannel[Math.max(0, rows - 1)][cols];
        for (int r = 0; r < rows - 1; r++) {
            for (int c = 0; c < cols; c++) {
                vertical[r][c] = new RendezvousChannel();
                channelRefs.add(new ChannelViewRef(
                        vertical[r][c],
                        r, c, Command.Port.DOWN,
                        r + 1, c, Command.Port.UP
                ));
            }
        }

        // One endpoint slot per silo per direction.
        // Each slot holds a RendezvousChannel, InputStreamState, OutputStreamState,
        // or null (no neighbor = permanently blocked).
        Object[][] up = new Object[rows][cols];
        Object[][] down = new Object[rows][cols];
        Object[][] left = new Object[rows][cols];
        Object[][] right = new Object[rows][cols];

        // Wire inter-silo channels
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols - 1; c++) {
                RendezvousChannel ch = horizontal[r][c];
                right[r][c] = ch;
                left[r][c + 1] = ch;
            }
        }

        for (int r = 0; r < rows - 1; r++) {
            for (int c = 0; c < cols; c++) {
                RendezvousChannel ch = vertical[r][c];
                down[r][c] = ch;
                up[r + 1][c] = ch;
            }
        }

        // Wire boundary streams
        for (Factory.StreamSpec spec : factory.streams()) {
            int row = spec.row();
            int col = spec.col();

            Object endpoint;
            if (spec.kind() == Factory.StreamKind.INPUT) {
                InputStreamState state = new InputStreamState(spec.name(), spec.values());
                inputStreams.add(state);
                endpoint = state;
            } else {
                OutputStreamState state = new OutputStreamState(spec.name(), spec.values());
                outputStreams.add(state);
                endpoint = state;
            }

            endpointMeta.put(endpoint, new StreamMeta(spec.name(), spec.kind(), row, col));

            //Added for handling


            // Row out of bounds: attach to nearest row's UP or DOWN port
            if (row < 0) {
                up[0][col] = endpoint;
            } else if (row >= rows) {
                down[rows - 1][col] = endpoint;
            } else if (col < 0) {
                left[row][0] = endpoint;
            } else {
                right[row][cols - 1] = endpoint;
            }
        }

        // Build one PortAdapter per silo
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                adapters[r][c] = buildAdapter(up[r][c], down[r][c], left[r][c], right[r][c]);
            }
        }

        startWorkers();
    }

    // -------------------------------------------------------------------------
    // Execution
    // -------------------------------------------------------------------------

    /**
     * Executes one global simulation tick.
     * Each worker is asked to attempt exactly one silo step. A silo that is blocked
     * on a port transfer does not advance its instruction index and is counted as
     * blocked for this tick. Silos with no instructions simply report that they have
     * nothing to do and thus are IDLE
     * If one or more silos execute a SLEEP instruction during the tick,
     * the simulator pauses globally for the maximum requested sleep duration before
     * returning. This matches the project rule that sleep halts the entire simulation,
     * not just one silo.
     * @return a summary of the completed tick
     * @throws IllegalStateException if the simulator has already been closed
     */
    public SimStep step() {
        if (closed) {
            throw new IllegalStateException("Simulator is closed");
        }

        currentStreamTransfers.clear();

        for (SiloWorker worker : workers) {
            worker.requestStep();
        }

        int executed = 0;
        int blocked = 0;
        int maxSleep = 0;

        for (SiloWorker worker : workers) {
            Silo.StepResult result = worker.awaitResult();
            switch (result.status()) {
                case EXECUTED -> {
                    executed++;
                    if (result.sleepSeconds() != null) {
                        maxSleep = Math.max(maxSleep, result.sleepSeconds());
                    }
                }
                case BLOCKED_ON_PORT -> blocked++;
                case NO_INSTRUCTIONS -> {
                    // Empty silo: nothing to do.
                }
            }
        }

        //sleep implementation
        if (maxSleep > 0) {
            try {
                Thread.sleep(maxSleep * 1000L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Simulation sleep interrupted", ex);
            }
        }

        return new SimStep(executed, blocked, maxSleep);
    }

    /**
     * Stops all worker threads and marks this simulator as closed.
     * After doing so, no additional calls to step are allowed.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;

        for (SiloWorker worker : workers) {
            worker.stopWorker();
        }
    }

    // -------------------------------------------------------------------------
    // Accessors
    // -------------------------------------------------------------------------

    /**
     * Returns the silo at the given grid position.
     * @param row silo row
     * @param col silo column
     * @return the silo at that position
     */
    public Silo silo(int row, int col) {
        return grid[row][col];
    }

    /**
     * @return the number of silo rows in the grid
     */
    public int rows() {
        return rows;
    }

    /**
     * @return the number of silo columns in the grid
     */
    public int cols() {
        return cols;
    }

    /**
     * Returns the current runtime states for all input streams.
     * @return an immutable snapshot list of input stream states
     */
    public List<InputStreamState> inputStreams() {
        return List.copyOf(inputStreams);
    }

    /**
     * Returns the current runtime states for all output streams.
     * @return an immutable snapshot list of output stream states
     */
    public List<OutputStreamState> outputStreams() {
        return List.copyOf(outputStreams);
    }

    /**
     * Builds GUI snapshot data for every inter-silo channel.
     * @return a list of channel views showing transfer direction, activity, and any
     * currently visible in-transfer value
     */
    public List<ChannelView> channelViews() {
        List<ChannelView> views = new ArrayList<>(channelRefs.size());


        for (ChannelViewRef ref : channelRefs) {
            views.add(new ChannelView(
                    ref.fromRow,
                    ref.fromCol,
                    ref.fromPort,
                    ref.toRow,
                    ref.toCol,
                    ref.toPort,
                    ref.channel.visibleValue(),
                    ref.channel.isActiveTransfer()
            ));
        }
        return views;
    }

    /**
     * Builds GUI snapshot data for boundary stream transfers that occurred during
     * the most recent tick.
     * @return a list of boundary transfer snapshots
     */
    public List<StreamTransferView> streamTransferViews() {
        List<StreamTransferView> views = new ArrayList<>(currentStreamTransfers.size());
        for (Map.Entry<StreamMeta, Integer> entry : currentStreamTransfers.entrySet()) {
            StreamMeta meta = entry.getKey();
            views.add(new StreamTransferView(
                    meta.name,
                    meta.kind,
                    meta.row,
                    meta.col,
                    entry.getValue()
            ));
        }
        return views;
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    /**
     * Creates a port adapter for one silo by wiring its four directional ports to
     * the corresponding neighbor channels or boundary stream endpoints.
     * @param up endpoint connected to the UP port
     * @param down endpoint connected to the DOWN port
     * @param left endpoint connected to the LEFT port
     * @param right endpoint connected to the RIGHT port
     * @return a port adapter that dispatches reads and writes to those endpoints
     */
    private Silo.PortAdapter buildAdapter(Object up, Object down, Object left, Object right) {
        return new Silo.PortAdapter() {
            @Override
            public Integer tryRead(Command.Port port) {
                return readFrom(switch (port) {
                    case UP -> up;
                    case DOWN -> down;
                    case LEFT -> left;
                    case RIGHT -> right;
                });
            }

            @Override
            public boolean tryWrite(Command.Port port, int value) {
                return writeTo(switch (port) {
                    case UP -> up;
                    case DOWN -> down;
                    case LEFT -> left;
                    case RIGHT -> right;
                }, value);
            }
        };
    }

    /**
     * Dispatches a port read to the correct endpoint type.
     * Reads from rendezvous channels attempt to consume an in-transfer value.
     * Reads from input streams consume the next stream value. Reads from unsupported
     * endpoints, such as output streams or missing neighbors, block by returning
     * null
     * @param endpoint the endpoint attached to the port
     * @return the read value, or null if the read cannot proceed yet
     */
    private Integer readFrom(Object endpoint) {
        if (endpoint instanceof RendezvousChannel ch) {
            return ch.tryRead();
        }
        if (endpoint instanceof InputStreamState stream) {
            Integer value = stream.nextValue();
            if (value != null) {
                recordStreamTransfer(endpoint, value);
            }
            return value;
        }
        // OutputStreamState or null: reading from here is not supported; silo blocks
        return null;
    }

    /**
     * Dispatches a port write to the correct endpoint type.
     * Writes to rendezvous channels attempt to participate in a blocking channel
     * handshake. Writes to output streams are recorded immediately. Writes to
     * unsupported endpoints, such as input streams or missing neighbors, fail and
     * therefore block the silo.
     * @param endpoint the endpoint attached to the port
     * @param value the value being written
     * @return T if the write succeeded, else F
     */
    private boolean writeTo(Object endpoint, int value) {
        if (endpoint instanceof RendezvousChannel ch) {
            return ch.tryWrite(value);
        }
        if (endpoint instanceof OutputStreamState stream) {
            stream.record(value);
            recordStreamTransfer(endpoint, value);
            return true;
        }
        // InputStreamState or null: writing here is not supported; silo blocks
        return false;
    }

    //Best practice is to use our favorite, the record
    private record ChannelViewRef(
            RendezvousChannel channel,
            int fromRow,
            int fromCol,
            Command.Port fromPort,
            int toRow,
            int toCol,
            Command.Port toPort
    ) {}

    private record StreamMeta(String name, Factory.StreamKind kind, int row, int col) {}

    /**
     * Records a boundary stream transfer so the GUI can display it during the next
     * view update.
     * @param endpoint the input or output stream endpoint involved in the transfer
     * @param value the value moved through that endpoint
     */
    private void recordStreamTransfer(Object endpoint, int value) {
        StreamMeta meta = endpointMeta.get(endpoint);
        if (meta != null) {
            currentStreamTransfers.put(meta, value);
        }
    }

    /**
     * Creates and starts one worker thread for every silo in the grid.
     */
    private void startWorkers() {
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                SiloWorker worker = new SiloWorker(
                        "silo-worker-" + r + "-" + c,
                        grid[r][c],
                        adapters[r][c]
                );
                workers.add(worker);
                worker.start();
            }
        }
    }
}