package ru.riscvcourse.compiler.runner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import rars.Launch;
import rars.riscv.hardware.*;

public final class RarsRunner {
    public static void main(String[] args) {
        Path snapshot = Path.of(args[0]);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> writeSnapshot(snapshot)));
        Launch.main(new String[]{"nc", "me", "ae101", "se102", "prog.s"});
    }

    private static void writeSnapshot(Path snapshot) {
        var rows = new ArrayList<String>();
        var integer = RegisterFile.getRegisters();
        for (int i = 0; i < integer.length; i++) {
            add(rows, "integer", "x" + i + " (" + integer[i].getName() + ")", integer[i], 8);
        }
        add(rows, "integer", "pc", RegisterFile.getProgramCounterRegister(), 8);
        for (Register register : FloatingPointRegisterFile.getRegisters()) {
            add(rows, "floating", register.getName(), register, 16);
        }
        for (Register register : ControlAndStatusRegisterFile.getRegisters()) {
            add(rows, "csr", register.getName(), register, 8);
        }
        try {
            Files.write(snapshot, rows);
        } catch (IOException exception) {
            System.err.println("Could not save RARS register state");
        }
    }

    private static void add(ArrayList<String> rows, String bank, String name, Register register, int width) {
        long raw = register.getValueNoNotify();
        long value = width == 8 ? raw & 0xffffffffL : raw;
        rows.add(bank + "\t" + name + "\t0x" + String.format("%0" + width + "x", value));
    }
}
