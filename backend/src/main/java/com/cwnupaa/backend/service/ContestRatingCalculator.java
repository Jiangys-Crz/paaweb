package com.cwnupaa.backend.service;

import java.util.Arrays;
import java.util.List;

/** Integer arithmetic and corrections of Hydro's cf_like_v1_4. Ranks may be half-integers for ties. */
final class ContestRatingCalculator {
    private static final int[] WITHHELD = {1400, 900, 550, 300, 150, 50, 0};

    record State(int internal, int rating, int count, int peak) {
        static final State INITIAL = new State(1400, 0, 0, 0);

        State advance(int performanceDelta) {
            int nextInternal = internal + performanceDelta;
            int nextRating = Math.max(0, nextInternal - withheld(count + 1));
            return new State(nextInternal, nextRating, count + 1, Math.max(peak, nextRating));
        }

        State advanceTeam(int displayDelta) {
            int nextRating = rating + displayDelta;
            return new State(nextRating + withheld(count + 1), nextRating, count + 1, Math.max(peak, nextRating));
        }
    }

    private static int withheld(int count) {
        return WITHHELD[Math.min(count, WITHHELD.length - 1)];
    }

    record Input(int internal, double rank) {}

    private static double expected(List<Input> inputs, int owner, int value) {
        double sum = 1;
        for (int j = 0; j < inputs.size(); j++) {
            if (j != owner) sum += 1.0 / (1 + Math.pow(10, ((double) value - inputs.get(j).internal()) / 400));
        }
        return sum;
    }

    static int[] performanceDeltas(List<Input> inputs) {
        int size = inputs.size();
        int[] deltas = new int[size];
        long sum = 0;
        for (int i = 0; i < size; i++) {
            Input input = inputs.get(i);
            double seed = expected(inputs, i, input.internal());
            double target = Math.sqrt(seed * input.rank());
            if (!(seed > 1 && seed < size && target > 1 && target < size))
                throw new IllegalArgumentException("Rating rank is out of range");
            int low = input.internal() - 400;
            int high = input.internal() + 400;
            while (expected(inputs, i, low) < target) low = Math.subtractExact(low, Math.abs(low) + 400);
            while (expected(inputs, i, high) >= target) high = Math.addExact(high, Math.abs(high) + 400);
            while (high - low > 1) {
                int mid = low + (high - low) / 2;
                if (expected(inputs, i, mid) >= target) low = mid;
                else high = mid;
            }
            deltas[i] = (low - input.internal()) / 2;
            sum += deltas[i];
        }
        int first = -(int)(sum / size) - 1;
        int[] strengths = inputs.stream().mapToInt(Input::internal).sorted().toArray();
        int threshold = strengths[size - Math.min(size, (int)(4 * Math.sqrt(size)))];
        int leaders = 0;
        long leadersSum = 0;
        for (int i = 0; i < size; i++) {
            deltas[i] += first;
            if (inputs.get(i).internal() >= threshold) {
                leaders++;
                leadersSum += deltas[i];
            }
        }
        int second = Math.clamp(-(int)(leadersSum / leaders), -10, 0);
        Arrays.setAll(deltas, i -> deltas[i] + second);
        return deltas;
    }
}
