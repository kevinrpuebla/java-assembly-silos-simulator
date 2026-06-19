// A single silo. Holds its own ACC, BAK, program counter, and parsed program.
public final class Silo {
    // Port interface used by the interpreter. null/false means "not ready yet".
    public interface PortAdapter {
        Integer tryRead(Command.Port port);

        boolean tryWrite(Command.Port port, int value);
    }

    // Default adapter when no ports are wired. Every port action blocks.
    public static final PortAdapter NO_PORTS = new PortAdapter() {
        @Override
        public Integer tryRead(Command.Port port) {
            return null;
        }

        @Override
        public boolean tryWrite(Command.Port port, int value) {
            return false;
        }
    };

    // Result status of one step() call.
    public enum StepStatus {
        EXECUTED,
        BLOCKED_ON_PORT,
        NO_INSTRUCTIONS
    }

    // Returned by step(). sleepSeconds is set only when a SLEEP instruction executes.
    public record StepResult(StepStatus status, Integer sleepSeconds) {
        public static StepResult executed() {
            return new StepResult(StepStatus.EXECUTED, null);
        }

        public static StepResult executedSleep(int seconds) {
            return new StepResult(StepStatus.EXECUTED, seconds);
        }

        public static StepResult blockedOnPort() {
            return new StepResult(StepStatus.BLOCKED_ON_PORT, null);
        }

        public static StepResult noInstructions() {
            return new StepResult(StepStatus.NO_INSTRUCTIONS, null);
        }
    }


    // The parsed program for this silo (instructions + label map).
    private final Parser.ParsedProgram program;

    //Accumulator register
    private int acc;

    //Backup register
    private int bak;

    //Index of the next instruction to execute.
    private int instructionIndex;

    //Cached value mid-MOVE when source port was read but destination port wasn't ready yet.
    //Prevents the source value from being lost when retrying a blocked MOVE.
    private Integer pendingMoveValue = null;

    // Creates a silo. ACC and BAK start at 0, execution starts at instruction 0.
    public Silo(Parser.ParsedProgram program) {
        this.program = program;
        this.acc = 0;
        this.bak = 0;
        this.instructionIndex = 0;
    }

    // Returns current ACC value.
    public int acc() {
        return acc;
    }

    // Returns current BAK value.
    public int bak() {
        return bak;
    }

    // Returns the index of the next instruction to execute.
    public int instructionIndex() {
        return instructionIndex;
    }

    // Returns the parsed program assigned to this silo.
    public Parser.ParsedProgram program() {
        return program;
    }

    // Sets the ACC register.
    public void setAcc(int acc) {
        this.acc = acc;
    }

    // Sets the BAK register.
    public void setBak(int bak) {
        this.bak = bak;
    }

    // Sets the instruction index.
    public void setInstructionIndex(int instructionIndex) {
        this.instructionIndex = instructionIndex;
    }

    // Executes one instruction using the default no-ports adapter.
    public StepResult step() {
        return step(NO_PORTS);
    }

    // Executes one instruction. Returns BLOCKED_ON_PORT if a port isn't ready yet.
    public StepResult step(PortAdapter ports) {
        if (program.instructions().isEmpty()) {
            return StepResult.noInstructions();
        }

        instructionIndex = wrapIndex(instructionIndex, program.instructions().size());
        Command command = program.instructions().get(instructionIndex);

        if (command instanceof Command.NOOP) {
            advance(1);
            return StepResult.executed();
        }

        if (command instanceof Command.SWAP) {
            int oldAcc = acc;
            acc = bak;
            bak = oldAcc;
            advance(1);
            return StepResult.executed();
        }

        if (command instanceof Command.SAVE) {
            bak = acc;
            advance(1);
            return StepResult.executed();
        }

        if (command instanceof Command.NEGATE) {
            acc = -acc;
            advance(1);
            return StepResult.executed();
        }

        if (command instanceof Command.MOVE move) {
            // If we already read the source value on a previous blocked attempt, reuse it.
            if (pendingMoveValue == null) {
                Integer value = tryReadSrc(move.src(), ports);
                if (value == null) {
                    return StepResult.blockedOnPort();
                }
                pendingMoveValue = value;
            }

            boolean wrote = tryWriteDst(move.dst(), pendingMoveValue, ports);
            if (!wrote) {
                return StepResult.blockedOnPort();
            }
            pendingMoveValue = null;
            advance(1);
            return StepResult.executed();
        }

        if (command instanceof Command.ADD add) {
            Integer value = tryReadSrc(add.src(), ports);
            if (value == null) {
                return StepResult.blockedOnPort();
            }

            acc += value;
            advance(1);
            return StepResult.executed();
        }

        if (command instanceof Command.SUB sub) {
            Integer value = tryReadSrc(sub.src(), ports);
            if (value == null) {
                return StepResult.blockedOnPort();
            }

            acc -= value;
            advance(1);
            return StepResult.executed();
        }

        if (command instanceof Command.JUMP jump) {
            instructionIndex = lookupLabelIndex(jump.label());
            return StepResult.executed();
        }

        if (command instanceof Command.JEZ jez) {
            if (acc == 0) {
                instructionIndex = lookupLabelIndex(jez.label());
            } else {
                advance(1);
            }
            return StepResult.executed();
        }

        if (command instanceof Command.JNZ jnz) {
            if (acc != 0) {
                instructionIndex = lookupLabelIndex(jnz.label());
            } else {
                advance(1);
            }
            return StepResult.executed();
        }

        if (command instanceof Command.JGZ jgz) {
            if (acc > 0) {
                instructionIndex = lookupLabelIndex(jgz.label());
            } else {
                advance(1);
            }
            return StepResult.executed();
        }

        if (command instanceof Command.JLZ jlz) {
            if (acc < 0) {
                instructionIndex = lookupLabelIndex(jlz.label());
            } else {
                advance(1);
            }
            return StepResult.executed();
        }

        if (command instanceof Command.JRO jro) {
            Integer offset = tryReadSrc(jro.offset(), ports);
            if (offset == null) {
                return StepResult.blockedOnPort();
            }

            advance(offset);
            return StepResult.executed();
        }

        if (command instanceof Command.SLEEP sleep) {
            advance(1);
            return StepResult.executedSleep(sleep.seconds());
        }

        throw new IllegalStateException("Unhandled command type: " + command.getClass().getName());
    }

    //Attemps to read source w/ ports
    private Integer tryReadSrc(Command.Src src, PortAdapter ports) {
        if (src instanceof Command.Src.Literal literal) {
            return literal.value();
        }

        if (src instanceof Command.Src.RegisterRef registerRef) {
            return switch (registerRef.register()) {
                case ACC -> acc;
                case BAK -> bak;
                case NIL -> 0;
            };
        }

        if (src instanceof Command.Src.PortRef portRef) {
            return ports.tryRead(portRef.port());
        }

        throw new IllegalStateException("Unhandled source type: " + src.getClass().getName());
    }

    //Attempts to write @ given destination
    private boolean tryWriteDst(Command.Dst dst, int value, PortAdapter ports) {
        if (dst instanceof Command.Dst.RegisterRef registerRef) {
            if (registerRef.register() == Command.WritableRegister.ACC) {
                acc = value;
            }
            return true;
        }

        if (dst instanceof Command.Dst.PortRef portRef) {
            return ports.tryWrite(portRef.port(), value);
        }

        throw new IllegalStateException("Unhandled destination type: " + dst.getClass().getName());
    }

    //Good time saver to just look up a specific label for JUMP commands
    private int lookupLabelIndex(String label) {
        Integer target = program.labelToInstructionIndex().get(label);
        if (target == null) {
            throw new IllegalStateException("Unknown label: " + label);
        }
        return target;
    }

    private void advance(int offset) {
        instructionIndex = wrapIndex(instructionIndex + offset, program.instructions().size());
    }

    //Used to wraparound if needbe
    private int wrapIndex(int index, int size) {
        int wrapped = index % size;
        if (wrapped < 0) {
            wrapped += size;
        }
        return wrapped;
    }
}