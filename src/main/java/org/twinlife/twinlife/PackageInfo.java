/*
 *  Copyright (c) 2019-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife;

/**
 * Describe information about the installed application.
 */
public class PackageInfo {

    public String versionCode;

    public String versionName;

    public String packageName;

    public String installerName;

    // Time of the last install or update of the application in milliseconds (0 if not known).
    public long lastUpdateTime;
}
