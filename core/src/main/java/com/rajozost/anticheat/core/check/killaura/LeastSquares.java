package com.rajozost.anticheat.core.check.killaura;

import java.util.Arrays;

/**
 * Least squares with a few terms: the normal equations, added up observation by observation, and their Cholesky factor.
 * O(terms^2) per observation, O(terms^3) per solution, no allocation after construction.
 */
final class LeastSquares {

    private final int terms;
    /** The terms of the observation {@link #add} counts. */
    final double[] row;
    /** The normal equations' right side; the coefficients once {@link #solve} ran on it. */
    final double[] right;
    /** Their matrix, and later its factor, in the lower half. */
    private final double[] matrix;

    LeastSquares(int terms) {
        this.terms = terms;
        row = new double[terms];
        right = new double[terms];
        matrix = new double[terms * terms];
    }

    /** Starts over; {@code ridge} is added to the diagonal. */
    void clear(double ridge) {
        Arrays.fill(right, 0.0D);
        Arrays.fill(matrix, 0.0D);
        for (int r = 0; r < terms; r++) {
            matrix[r * terms + r] = ridge;
        }
    }

    /** Counts {@link #row}, which should explain {@code y}. */
    void add(double y) {
        for (int r = 0; r < terms; r++) {
            double v = row[r];
            right[r] += v * y;
            for (int c = 0; c <= r; c++) {
                matrix[r * terms + c] += v * row[c];
            }
        }
    }

    /** Factors the matrix; false if a pivot is at most {@code least} times the largest square: the terms say the same. */
    boolean factor(double least) {
        double[] a = matrix;
        double largest = 0.0D;
        for (int r = 0; r < terms; r++) {
            largest = Math.max(largest, a[r * terms + r]);
        }
        for (int c = 0; c < terms; c++) {
            for (int r = c; r < terms; r++) {
                double v = a[r * terms + c];
                for (int k = 0; k < c; k++) {
                    v -= a[r * terms + k] * a[c * terms + k];
                }
                if (r > c) {
                    a[r * terms + c] = v / a[c * terms + c];
                } else if (v > least * largest) {
                    a[r * terms + c] = Math.sqrt(v);
                } else {
                    return false;
                }
            }
        }
        return true;
    }

    /** Replaces {@code b} with the solution for it; after {@link #factor}. */
    void solve(double[] b) {
        double[] a = matrix;
        for (int r = 0; r < terms; r++) {
            double v = b[r];
            for (int k = 0; k < r; k++) {
                v -= a[r * terms + k] * b[k];
            }
            b[r] = v / a[r * terms + r];
        }
        for (int r = terms - 1; r >= 0; r--) {
            double v = b[r];
            for (int k = r + 1; k < terms; k++) {
                v -= a[k * terms + r] * b[k];
            }
            b[r] = v / a[r * terms + r];
        }
    }
}
