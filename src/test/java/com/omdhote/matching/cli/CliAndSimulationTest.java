package com.omdhote.matching.cli;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class CliAndSimulationTest {

    private static String run(String script) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        new Cli(out).run(new BufferedReader(new StringReader(script)), false, false);
        return bytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    public void matchingThroughTheCommandLine() throws IOException {
        String output = run("SELL AAPL 100 150.25\nBUY AAPL 60 150.25\nBOOK AAPL\n");

        assertTrue(output, output.contains("Order 1 NEW"));
        assertTrue(output, output.contains("TRADE #1 AAPL 60 @ 150.25  (buy order 2, sell order 1)"));
        assertTrue(output, output.contains("Order 2 FILLED"));
        assertTrue(output, output.contains("ASK     150.25  x     40  (1 order)"));
    }

    @Test
    public void cancelAndErrorMessages() throws IOException {
        String output = run("BUY AAPL 10 100.00\nCANCEL 1\nCANCEL 1\nBUY AAPL ten 100\nBUY AAPL 10 100.555\n"
                + "MARKET HOLD AAPL 5\nBUY AAPL 0 100\nFLY\nBUY\n");

        assertTrue(output, output.contains("Order 1 cancelled."));
        assertTrue(output, output.contains("Order 1 is not on the book"));
        assertTrue(output, output.contains("quantity must be a whole number"));
        assertTrue(output, output.contains("at most 2 decimals"));
        assertTrue(output, output.contains("side must be BUY or SELL"));
        assertTrue(output, output.contains("Rejected: quantity must be positive"));
        assertTrue(output, output.contains("Unknown command 'FLY'"));
        assertTrue(output, output.contains("missing symbol"));
    }

    @Test
    public void quitStopsReadingCommands() throws IOException {
        String output = run("QUIT\nBUY AAPL 10 100.00\n");

        assertEquals("", output);
    }

    @Test
    public void demoScriptRunsWithoutErrors() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        new Cli(out).run(new BufferedReader(new StringReader(Main.DEMO_SCRIPT)), false, true);
        String output = bytes.toString(StandardCharsets.UTF_8);

        assertTrue(output, !output.contains("Error:") && !output.contains("Unknown command"));
        assertTrue(output, output.contains("TRADE #5 AAPL 120 @ 150.40"));
    }

    @Test
    public void simulationKeepsEveryBookConsistent() throws InterruptedException {
        Simulation.Report single = Simulation.run(new Simulation.Config(20_000, 1, 2, 7));
        assertTrue(single.invariantMessage(), single.invariantsOk());
        assertEquals(single.submitted() + single.cancelsTried(), 20_000);
        assertTrue(single.trades() > 0);
        assertTrue(single.p99Nanos() >= single.p50Nanos());

        Simulation.Report multi = Simulation.run(new Simulation.Config(20_000, 4, 2, 7));
        assertTrue(multi.invariantMessage(), multi.invariantsOk());
        assertTrue(multi.trades() > 0);
    }
}
