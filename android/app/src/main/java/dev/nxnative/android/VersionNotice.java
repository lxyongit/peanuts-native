package dev.nxnative.android;

import android.content.Context;

import dev.peanuts.ui.UiText;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Display version numbers separately from the update and module IDs used by the build checks. */
public final class VersionNotice {
    private static String update(Context c, long v) {
        return v == 0 ? UiText.label(c, "Base game") : UiText.format(c, "Update %1$s", v);
    }

    private static String build(Context c, long v, String shown, String main) {
        String version = update(c, v);
        if (shown != null) version = shown + " (" + version + ")";
        return main == null ? version : version + " · main " + main.substring(0, Math.min(16, main.length())) + "…";
    }

    private static String versions(Context c, String current, String tested) {
        return UiText.format(c, "Current version: %1$s", current) + "\n" + UiText.format(c, "Tested versions: %1$s", tested);
    }

    public static String buildWarning(Context c, String current, String tested) {
        return versions(c, current, tested) + "\n" + UiText.label(c,
                "The game may not start, may crash or display incorrectly. The first build scans every shader and may take longer. Your game files and saves will not change.");
    }

    private final List<String> tested = new ArrayList<>();
    private final StringBuilder details = new StringBuilder();

    private VersionNotice(Context c, Profile profile) {
        details.append(profile.titleId).append("\n").append(UiText.label(c, "Tested builds"));
        for (Map.Entry<Long, Map<String, String>> entry : profile.buildMap().entrySet()) {
            long v = entry.getKey();
            String shown = profile.display(v);
            tested.add(shown == null ? update(c, v) : shown);
            details.append("\n").append(build(c, v, shown, entry.getValue().get("main")));
        }
    }

    /** Called on the build worker. A blank line separates the collapsed diagnostics in the launch dialog. */
    public static String forDump(Context c, File dump, String titleId) {
        Profile profile = Profile.of(titleId);
        String unknown = UiText.label(c, "Unknown");
        String untested = UiText.label(c, "This game version is untested.") + "\n";
        if (profile == null) return untested + buildWarning(c, unknown, unknown);
        VersionNotice notice = new VersionNotice(c, profile);
        notice.details.append("\n").append(UiText.label(c, "Game files"));
        String current = unknown;
        for (long v : DumpLayout.versions(dump)) {
            String shown = DumpLayout.shownVersion(dump, v);
            current = shown == null ? update(c, v) : shown;
            notice.details.append("\n").append(build(c, v, shown, DumpLayout.mainBuild(dump, v)));
        }
        return untested + buildWarning(c, current, String.join(", ", notice.tested)) + "\n\n" + notice.details;
    }

    static dev.peanuts.ui.Sheet play(MainActivity a, Pack pack, File game, BuildCheck.Result check) {
        String message = check.message, detail = check.detail;
        Profile profile = Profile.of(pack.titleId);
        if (check.kind == BuildCheck.Kind.UNSUPPORTED && profile != null) {
            VersionNotice notice = new VersionNotice(a, profile);
            long v = BuildCheck.parse(pack.version);
            String shown = v < 0 ? null : DumpLayout.shownVersion(game, v);
            String current = shown != null ? shown : v < 0 ? pack.version : update(a, v);
            message = UiText.label(a, profile.name) + "\n" + versions(a, current, String.join(", ", notice.tested));
            detail = notice.details + "\n" + UiText.label(a, "Pack") + "\n"
                    + build(a, v, shown, BuildCheck.builds(pack).get("main"));
        }
        return Ui.explain(a, "Untested game version", message + "\n\n" + UiText.label(a, PrepareText.ANYWAY_WARNING),
                detail + "\n" + UiText.label(a, "Pack") + ": " + pack.dir);
    }
}
