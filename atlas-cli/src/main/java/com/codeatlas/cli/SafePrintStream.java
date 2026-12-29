package com.codeatlas.cli;

import com.codeatlas.model.SafeText;

import java.io.PrintStream;

/**
 * The console streams of the program. Commands already clean the values that they print.
 * This class is the last check for all other text, such as the message of an error.
 */
final class SafePrintStream extends PrintStream {

    SafePrintStream(PrintStream console) {
        super(console, true, console.charset());
    }

    @Override
    public void print(String s) {
        super.print(SafeText.block(String.valueOf(s)));
    }

    @Override
    public void print(Object o) {
        print(String.valueOf(o));
    }

    @Override
    public void print(char c) {
        print(String.valueOf(c));
    }

    @Override
    public void print(char[] s) {
        print(new String(s));
    }

    // PrintStream does not promise that its other methods call the ones above.

    @Override
    public void println(String s) {
        print(s + System.lineSeparator());
    }

    @Override
    public void println(Object o) {
        println(String.valueOf(o));
    }

    @Override
    public void println(char c) {
        println(String.valueOf(c));
    }

    @Override
    public void println(char[] s) {
        println(new String(s));
    }

    @Override
    public PrintStream printf(String format, Object... args) {
        return format(format, args);
    }

    @Override
    public PrintStream format(String format, Object... args) {
        print(String.format(format, args));
        return this;
    }

    @Override
    public PrintStream append(CharSequence text) {
        print(String.valueOf(text));
        return this;
    }
}
