package com.terminalvelocitycabbage.tvscript.benchmark;

import com.terminalvelocitycabbage.tvevents.Event;
import com.terminalvelocitycabbage.tvevents.EventBus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongToDoubleFunction;
import java.util.function.LongUnaryOperator;

/** What's measured, written in Java. Each one is also a script with the same name in resources, which has to have the same result */
public enum Workload {

    CALLS(20, Workload::fibonacci),
    LOOPS(3_000, Workload::countPrimes),
    METHODS(10_000, size -> {
        Particle particle = new Particle(1, 0);
        for (long i = 1; i <= size; i++) particle.move(0.001);
        return particle.x;
    }),
    FUNCTIONS(10_000, size -> {
        long step = size % 7 + 1;
        return repeat(size, value -> (value * 31 + step) % 1013); // adding alone would be optimized to a single multiplication
    }),
    LISTS(10_000, size -> {
        List<Long> numbers = new ArrayList<>();
        for (long i = 1; i <= size; i++) numbers.add(i % 64);
        for (int i = 1; i < numbers.size(); i++) numbers.set(i, numbers.get(i) + numbers.get(i - 1) % 8);
        long sum = 0;
        for (long number : numbers) sum += number;
        return sum;
    }),
    MAPS(10_000, size -> {
        Map<String, Long> counts = new HashMap<>();
        String[] names = {"oak", "pine", "birch", "maple"};
        for (String name : names) counts.put(name, 0L);
        for (long i = 1; i <= size; i++) {
            String name = names[(int) (i % 4)];
            counts.put(name, counts.get(name) + i);
        }
        return counts.get("pine");
    }),
    STRINGS(2_000, size -> {
        long matches = 0;
        for (long i = 1; i <= size; i++) {
            String name = "tree " + i % 10 + " of " + size;
            if (name.equals("tree 3 of " + size)) matches++;
        }
        return matches;
    }),
    EVENTS(1_000, size -> {
        long[] sum = {0};
        EventBus events = new EventBus();
        events.subscribe(Tick.class).handle(tick -> sum[0] += tick.amount());
        for (long i = 1; i <= size; i++) events.publish(new Tick(i)).now().join();
        return sum[0];
    }),
    NATIVES(10_000, size -> {
        Vector position = new Vector(0, 0);
        Vector speed = new Vector(0.5, 0.25);
        for (long i = 1; i <= size; i++) position = position.plus(speed);
        return position.x + position.y;
    });

    /** How much work it is, small enough for the interpreter and big enough to not only measure the event that starts it */
    final long size;
    final LongToDoubleFunction java;

    Workload(long size, LongToDoubleFunction java) {
        this.size = size;
        this.java = java;
    }

    private record Tick(long amount) implements Event {}

    private static final class Particle {
        double x;
        double y;

        Particle(double x, double y) {
            this.x = x;
            this.y = y;
        }

        void move(double angle) {
            x += angle * y;
            y -= angle * x;
        }
    }

    private static long fibonacci(long n) {
        return n < 2 ? n : fibonacci(n - 1) + fibonacci(n - 2);
    }

    private static long countPrimes(long size) {
        long count = 0;
        for (long number = 2; number <= size; number++) {
            boolean isPrime = true;
            long divisor = 2;
            while (divisor * divisor <= number) {
                if (number % divisor == 0) {
                    isPrime = false;
                    break;
                }
                divisor++;
            }
            if (isPrime) count++;
        }
        return count;
    }

    private static long repeat(long times, LongUnaryOperator function) {
        long value = 0;
        for (long i = 1; i <= times; i++) value = function.applyAsLong(value);
        return value;
    }
}
