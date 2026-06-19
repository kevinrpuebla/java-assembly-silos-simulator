public sealed interface Command {
    // Cardinal ports used for neighbor and stream communication.
    enum Port {
        UP,
        RIGHT,
        DOWN,
        LEFT
    }

    // Registers that are valid to read from as [SRC].
    enum ReadableRegister {
        ACC,
        BAK,
        NIL
    }

    // Registers that are valid to write to as [DST].
    enum WritableRegister {
        ACC,
        NIL
    }

    // All valid source operand forms: register, port, or integer literal.
    sealed interface Src {
        // Source operand that reads a register value.
        record RegisterRef(ReadableRegister register) implements Src {}

        // Source operand that reads from a port.
        record PortRef(Port port) implements Src {}

        // Source operand that reads a constant integer value.
        record Literal(int value) implements Src {}
    }

    // All valid destination operand forms: register or port.
    sealed interface Dst {
        // Destination operand that writes to a register.
        record RegisterRef(WritableRegister register) implements Dst {}

        // Destination operand that writes to a port.
        record PortRef(Port port) implements Dst {}
    }

    //Does nothing
    record NOOP() implements Command {}

    //Move from source to destination
    record MOVE(Src src, Dst dst) implements Command {}

    //Exchanges the values of ACC and BAK
    record SWAP() implements Command {}

    //Copies the value of ACC into BAK. ACC is unchanged.
    record SAVE() implements Command {}

    //Adds the value of [SRC] to ACC. Result stored in ACC
    record ADD(Src src) implements Command {}

    //Subtracts the value of [SRC] from ACC. Result stored in ACC
    record SUB(Src src) implements Command {}

    //Negates ACC. Zero remains zero
    record NEGATE() implements Command {}

    //Unconditionally jumps to the instruction immediately following [LABEL]
    record JUMP(String label) implements Command {}

    //Jumps to [LABEL] if ACC == 0. Otherwise, falls through to the next instruction
    record JEZ(String label) implements Command {}

    //Jumps to [LABEL] if ACC != 0. Otherwise, falls through
    record JNZ(String label) implements Command {}

    //Jumps to [LABEL] if ACC > 0. Otherwise, falls through
    record JGZ(String label) implements Command {}

    //Jumps to [LABEL] if ACC < 0. Otherwise, falls through
    record JLZ(String label) implements Command {}

    //Performs a relative jump by the offset given by [SRC]
    record JRO(Src offset) implements Command {}

    //Pauses all silos for the given number of seconds. Every silo must wait for the
    //sleeping silo to wake up before any silo can continue. (Global State)
    record SLEEP(int seconds) implements Command {}
}