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
package io.github.opencubicchunks.cubicchunks.core.server;

import net.minecraftforge.fml.common.StartupQuery;

/**
 * The stop Cubature asks of a server it will not let start or go on, and what a dedicated server's process exits
 * with after it. The game's dedicated server exits with 0 whatever stopped it, so a host could not tell this stop
 * from one an operator asked for; the code is given to the game's own exit call in {@code MixinDedicatedServer}.
 */
public final class ServerRefusal {
    /** A configuration error, as {@code sysexits.h} numbers it: what the process exits with after such a stop. */
    public static final int EXIT_CODE = 78;

    private static volatile boolean asked;

    private ServerRefusal() {
    }

    /** A server is about to start: nothing has stopped it. */
    public static void serverAboutToStart() {
        asked = false;
    }

    /**
     * Says why, and tells the server to stop: in single player the client leaves its wait for the server as well.
     * Does not return: the stop is thrown through the caller, as the loader's own abort is.
     *
     * @throws StartupQuery.AbortedException always
     */
    public static void stop(String refusal) {
        asked = true;
        StartupQuery.notify(refusal);
        StartupQuery.abort();
    }

    /** Whether Cubature asked this server to stop. */
    public static boolean asked() {
        return asked;
    }

    /**
     * What the process exits with.
     *
     * @param given what the game was about to exit with
     */
    public static int exitCode(int given) {
        return asked ? EXIT_CODE : given;
    }
}
