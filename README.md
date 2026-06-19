[![Review Assignment Due Date](https://classroom.github.com/assets/deadline-readme-button-22041afd0340ce965d47ae6ef1cefeee28c7c493a6346c4f15d667ab976d596c.svg)](https://classroom.github.com/a/jOvyF_ER)

# CS351L - Assembly Silos Simulator

**Authors:** Kevin Puebla and Tristan Jerome

## Overview

This project implements a simulator for **Assembly Silos**, a grid of concurrent
virtual machines that execute a small assembly-like language and communicate via
directional ports.

Each silo has its own instruction stream and register state. At runtime, silos
execute in **lock-step**: one global tick asks every silo to attempt exactly one
instruction. Communication is blocking, so sends/receives synchronize through a
rendezvous-style channel.

## Key Features

- Grid-based simulation (up to 3x4 silos).
- Instruction support including `MOVE`, `ADD`, `SUB`, jumps, and `SLEEP`.
- Blocking directional communication (`UP`, `DOWN`, `LEFT`, `RIGHT`).
- Boundary `INPUT` and `OUTPUT` streams.
- JavaFX GUI for stepping, playing, and visualizing execution state.
- Threaded simulator with stress-test entry point.

## Architecture Summary

- `Parser`: Parses silo programs and full puzzle files.
- `Factory`: Immutable model of one puzzle instance (title, grid, programs,
	streams).
- `Silo`: Executes one parsed program and maintains `ACC`, `BAK`, and
	instruction index.
- `Simulator`: Wires silos, channels, and streams; coordinates global stepping.
- `SiloGUI`: JavaFX visualization and user controls.

## Input File Format (High-Level)

A puzzle file contains:

1. Title line
2. Instruction text shown in GUI
3. `GRID` section with `[rows] [cols]`
4. One program per silo, each terminated by `END`
5. Stream blocks (`INPUT(.NAME)` / `OUTPUT(.NAME)`), each terminated by `END`
6. Final `END`

Examples are available in [examples/](examples/) and [docs/](docs/).

## Running the Program

### IntelliJ

Create a run configuration:

- **Main class:** `SiloGUI`
- **Program arguments:** path to a puzzle file, for example:
	`examples/simple_example1.txt`

### Command Line

Compile and run from project root using your Java/JavaFX setup:

```bash
javac -d out src/*.java
java -cp out SiloGUI examples/simple_example1.txt
```

If your JavaFX runtime is not on the default classpath/module-path, include
your local JavaFX flags as required by your environment.

## Testing / Stress Testing

Use `SimulatorThreadedStressTest` to run multiple repeated puzzle executions and
check for race-condition regressions in the threaded stepping model.

## Notes

This implementation focuses on correctness and visibility:

- deterministic lock-step execution
- explicit blocking communication semantics
- GUI feedback for transfers and output correctness

## About Stream Names (`INPUT.*` / `OUTPUT.*`)

Current behavior in this codebase:

- The parser stores the stream header text as the stream name.
- The GUI renders that stored name directly in each stream column header.

So names like `INPUT.X` or `OUTPUT.A` are intended to display normally.
If a name appears missing, that should be treated as a formatting/parsing issue
to debug, not as a designed feature.

## Threading, Synchronization, and Transfers

The classes that run on separate threads are the silo worker threads created by
the `Simulator`. Each `Silo`
is owned by a dedicated `SiloWorker`, and each `SiloWorker` runs on its own
Java `Thread`. This satisfies the requirement that all silos run concurrently on
separate threads.

Silos are synchronized in lock-step by the `Simulator`. During each global tick,
the simulator sends one step request to every `SiloWorker` and then waits for
all workers to report their result before starting the next tick. A silo that is
blocked on a port transfer does not advance its instruction index during that
tick, but it remains part of the overall simulation and retries on later ticks.

Transfers between silos use blocking rendezvous semantics. Neighboring silos are
connected by `RendezvousChannel` objects. When one silo writes to a port, the
write does not complete until the neighboring silo performs the matching read on
the opposite port. Likewise, a read blocks until a writer has provided a value.
This same edge-wiring model is used for boundary input and output streams, so
silo-to-stream communication follows the same blocking port behavior.


