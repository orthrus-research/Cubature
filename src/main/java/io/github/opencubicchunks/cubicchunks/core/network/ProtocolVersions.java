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

import net.minecraftforge.fml.common.versioning.ArtifactVersion;
import net.minecraftforge.fml.common.versioning.DefaultArtifactVersion;
import net.minecraftforge.fml.common.versioning.InvalidVersionSpecificationException;
import net.minecraftforge.fml.common.versioning.VersionRange;

import java.util.regex.Pattern;

import javax.annotation.Nullable;

/**
 * Which builds a client and a server of this mod accept from each other. The messages between them carry no version
 * of their own, so the mod's version stands for them: {@link #FLOOR} is raised whenever a message is added or
 * changed, and a build below it is refused at the handshake instead of being sent bytes it cannot read.
 *
 * <p>The newer side decides. A build that meets a newer one lets it through, since it cannot know what the newer
 * one still reads; the newer one then refuses anything below its floor.
 */
public final class ProtocolVersions {

    /**
     * The oldest build this one talks to. 0.2.0.0 brought block words in cube packets and block changes; 0.2.1.0
     * brought the client's request for a word ({@link PacketWordRequest}).
     */
    public static final String FLOOR = "1.12.2-0.2.1.0";

    /** The mod's part of a version: MAJORMOD.MAJORAPI.MINOR.PATCH, with an optional suffix. */
    private static final Pattern MOD_PART = Pattern.compile("\\d+\\.\\d+\\.\\d+\\.\\d+(-.+)?");

    private static final VersionRange ACCEPTED;

    static {
        try {
            ACCEPTED = VersionRange.createFromVersionSpec("[" + FLOOR + ",)");
        } catch (InvalidVersionSpecificationException e) {
            throw new Error(e);
        }
    }

    private ProtocolVersions() {
    }

    /** The builds accepted from the other side: {@link #FLOOR} and anything later. */
    public static VersionRange accepted() {
        return ACCEPTED;
    }

    /** Whether a version is written as a build writes it: the game's version, a dash, then the mod's part. */
    public static boolean known(String version) {
        int split = version.indexOf('-');
        return split >= 0 && MOD_PART.matcher(version.substring(split + 1)).matches();
    }

    /**
     * Whether this build, of version {@code own}, connects with a side whose mod list names {@code remote} for this
     * mod, or nothing ({@code null}). A client without the mod cannot join; a server without it can be joined. A
     * version that is not written as a build writes it is a development environment's, and is let through.
     */
    public static boolean accepts(String own, @Nullable String remote, boolean remoteIsClient) {
        if (remote == null) {
            return !remoteIsClient;
        }
        if (!known(own) || !known(remote)) {
            return true;
        }
        ArtifactVersion theirs = new DefaultArtifactVersion(remote);
        if (new DefaultArtifactVersion(own).compareTo(theirs) < 0) {
            return true; // the other side is newer: it decides
        }
        return ACCEPTED.containsVersion(theirs);
    }
}
