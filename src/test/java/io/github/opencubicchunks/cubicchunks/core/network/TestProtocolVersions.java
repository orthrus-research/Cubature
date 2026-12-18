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
package io.github.opencubicchunks.cubicchunks.core.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TestProtocolVersions {

    /** The build before the client's request for a word was added. */
    private static final String BEFORE = "1.12.2-0.2.0.0";
    private static final String NOW = ProtocolVersions.FLOOR;

    @Test
    public void theFloorIsTheBuildThatAddedTheWordRequest() {
        assertEquals("1.12.2-0.2.1.0", NOW);
    }

    @Test
    public void theSameBuildIsAcceptedOnBothSides() {
        assertTrue(ProtocolVersions.accepts(NOW, NOW, true));
        assertTrue(ProtocolVersions.accepts(NOW, NOW, false));
    }

    @Test
    public void aServerRefusesAClientBelowTheFloor() {
        assertFalse(ProtocolVersions.accepts(NOW, BEFORE, true));
        assertFalse(ProtocolVersions.accepts(NOW, "1.12.2-0.1.5.0", true));
    }

    @Test
    public void aClientRefusesAServerBelowTheFloor() {
        assertFalse(ProtocolVersions.accepts(NOW, BEFORE, false));
    }

    /** What the older build answers: its own check, with its own version, is the same code with an older floor. */
    @Test
    public void theOlderSideLeavesTheDecisionToTheNewerOne() {
        assertTrue(ProtocolVersions.accepts(BEFORE, NOW, true));
        assertTrue(ProtocolVersions.accepts(BEFORE, NOW, false));
    }

    @Test
    public void aLaterBuildIsAcceptedAndDecidesForItself() {
        assertTrue(ProtocolVersions.accepts(NOW, "1.12.2-0.2.2.0", true));
        assertTrue(ProtocolVersions.accepts(NOW, "1.12.2-0.3.0.0", false));
        assertTrue(ProtocolVersions.accepts("1.12.2-0.2.2.0", NOW, true));
    }

    @Test
    public void aDevelopmentBuildOfTheFloorIsAccepted() {
        assertTrue(ProtocolVersions.accepts(NOW, NOW + "-DEV", true));
        assertTrue(ProtocolVersions.accepts(NOW + "-DEV", NOW, false));
        assertFalse(ProtocolVersions.accepts(NOW + "-DEV", BEFORE, true));
        assertFalse(ProtocolVersions.accepts(NOW, BEFORE + "-DEV", true));
    }

    @Test
    public void aClientWithoutTheModCannotJoinAndAServerWithoutItCanBeJoined() {
        assertFalse(ProtocolVersions.accepts(NOW, null, true));
        assertTrue(ProtocolVersions.accepts(NOW, null, false));
    }

    @Test
    public void aVersionNoBuildWritesIsLetThrough() {
        assertFalse(ProtocolVersions.known("9999.9999.9999.9"));
        assertFalse(ProtocolVersions.known("1.12.2-"));
        assertFalse(ProtocolVersions.known("1.12.2-0.2.1"));
        assertTrue(ProtocolVersions.known(NOW));
        assertTrue(ProtocolVersions.known(NOW + "-DEV"));
        assertTrue(ProtocolVersions.accepts("9999.9999.9999.9", BEFORE, true));
        assertTrue(ProtocolVersions.accepts(NOW, "9999.9999.9999.9", true));
    }
}
