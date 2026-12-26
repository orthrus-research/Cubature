/*
 *  This file is part of Cubic Chunks Mod, licensed under the MIT License (MIT).
 *
 *  Copyright (c) 2026 Orthrus Research
 *
 *  Permission is hereby granted, free of charge, to any person obtaining a copy
 *  of this software and associated documentation files (the "Software"), to deal
 *  in the Software without restriction, including without limitation the rights
 *  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 *  copies of the Software, and to permit persons to whom the Software is
 *  furnished to do so, subject to the following conditions:
 *
 *  The above copyright notice and this permission notice shall be included in
 *  all copies or substantial portions of the Software.
 *
 *  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 *  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 *  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 *  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 *  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 *  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 *  THE SOFTWARE.
 */
package io.github.opencubicchunks.cubicchunks.core;

import com.google.common.collect.ImmutableRangeSet;
import com.google.common.collect.RangeSet;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import javax.annotation.Nullable;

/**
 * The three settings that decide which dimensions are cubic: {@code forceLoadCubicChunks},
 * {@code excludedDimensions} and {@code forceDimensionExcludes}, as they were at one moment.
 *
 * <p>A server holds them from its start to its stop ({@link #hold}, {@link #release}). What a dimension opens as
 * must not change under a running server: one that the start found cubic would open as the game's own, and a world
 * that is not cubic keeps block ids only up to the game's cap. While a server holds them, the configuration's own
 * fields are not what decides; a set command for one of them is refused, and whatever syncs the configuration puts
 * them back. The next start holds what the configuration says then.
 */
public final class ExclusionSettings {

    /** The names of the three settings, as the configuration and its set command know them. */
    public static final Set<String> NAMES = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "excludedDimensions", "forceDimensionExcludes", "forceLoadCubicChunks")));

    /** What the running server holds, or null while none runs. */
    @Nullable private static volatile ExclusionSettings held;

    public final CubicChunksConfig.ForceCCMode forceLoadCubicChunks;
    public final boolean forceDimensionExcludes;
    private final String[] excludedDimensions;
    private final ImmutableRangeSet<Integer> excluded;

    /**
     * @param excludedDimensions the setting as written, one id or range of ids an entry
     * @param excluded           the same as the ids it names
     */
    public ExclusionSettings(CubicChunksConfig.ForceCCMode forceLoadCubicChunks, boolean forceDimensionExcludes,
            String[] excludedDimensions, RangeSet<Integer> excluded) {
        this.forceLoadCubicChunks = forceLoadCubicChunks;
        this.forceDimensionExcludes = forceDimensionExcludes;
        this.excludedDimensions = excludedDimensions.clone();
        this.excluded = ImmutableRangeSet.copyOf(excluded);
    }

    /** A server starts: these are its settings until it stops. */
    public static void hold(ExclusionSettings settings) {
        held = settings;
    }

    /** No server runs: the next one holds what the configuration says when it starts. */
    public static void release() {
        held = null;
    }

    /** What the running server holds, or null while none runs. */
    @Nullable
    public static ExclusionSettings held() {
        return held;
    }

    /** Whether the settings exclude the dimension from cubic worlds. */
    public boolean excludes(int dimension) {
        return this.excluded.contains(dimension);
    }

    /** The {@code excludedDimensions} setting as written. */
    public String[] excludedDimensions() {
        return this.excludedDimensions.clone();
    }

    /** Whether the three values are these. */
    public boolean are(CubicChunksConfig.ForceCCMode forceLoadCubicChunks, boolean forceDimensionExcludes,
            String[] excludedDimensions) {
        return this.forceLoadCubicChunks == forceLoadCubicChunks && this.forceDimensionExcludes == forceDimensionExcludes
                && Arrays.equals(this.excludedDimensions, excludedDimensions);
    }

    /** The value of one of the three, as a command reports it. */
    public String valueOf(String option) {
        switch (option) {
            case "excludedDimensions":
                return Arrays.toString(this.excludedDimensions);
            case "forceDimensionExcludes":
                return String.valueOf(this.forceDimensionExcludes);
            case "forceLoadCubicChunks":
                return String.valueOf(this.forceLoadCubicChunks);
            default:
                throw new IllegalArgumentException(option);
        }
    }

    /** The three values, each with its name. */
    @Override
    public String toString() {
        StringBuilder text = new StringBuilder();
        for (String name : NAMES) {
            text.append(text.length() == 0 ? "" : ", ").append(name).append('=').append(valueOf(name));
        }
        return text.toString();
    }
}
