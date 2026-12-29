package io.last9.jenkins.plugins.last9.collect;

import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.scm.ChangeLogSet;
import jenkins.scm.RunWithSCM;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Collects SCM context (commit SHA, branch, summary) from the Git plugin if available.
 * Degrades gracefully if the Git plugin is not installed.
 */
public class ScmContextCollector implements AttributeCollector {

    static final int MAX_SUMMARY_CODE_POINTS = 512;

    private static final Logger LOGGER = Logger.getLogger(ScmContextCollector.class.getName());

    @Override
    public Map<String, String> collect(Run<?, ?> run, TaskListener listener) {
        Map<String, String> attrs = new LinkedHashMap<>();

        try {
            var env = run.getEnvironment(listener);

            String commitSha = env.get("GIT_COMMIT");
            if (commitSha != null && !commitSha.isBlank()) {
                attrs.put("scm_commit_sha", commitSha);
            }

            String branch = env.get("GIT_BRANCH");
            if (branch != null && !branch.isBlank()) {
                attrs.put("scm_branch", branch);
            }

            String gitUrl = env.get("GIT_URL");
            if (gitUrl != null && !gitUrl.isBlank()) {
                attrs.put("scm_url", gitUrl);
            }

            String gitAuthor = env.get("GIT_AUTHOR_NAME");
            if (gitAuthor != null && !gitAuthor.isBlank()) {
                attrs.put("scm_author", gitAuthor);
            }

            String summary = resolveSummary(run, env.get("CHANGE_TITLE"), env.get("GIT_COMMIT_MSG"));
            if (!summary.isEmpty()) {
                attrs.put("summary", summary);
            }
        } catch (NoClassDefFoundError e) {
            // Git plugin not installed — degrade gracefully
            LOGGER.log(Level.FINE, "Git plugin not available, skipping SCM context collection");
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error collecting SCM context", e);
        }

        return attrs;
    }

    private static String resolveSummary(Run<?, ?> run, String changeTitle, String gitCommitMessage) {
        String fromChangeSet = changeSetSummary(run);
        if (!fromChangeSet.isEmpty()) {
            return fromChangeSet;
        }
        String fromTitle = normalizeSummary(changeTitle);
        if (!fromTitle.isEmpty()) {
            return fromTitle;
        }
        return normalizeSummary(gitCommitMessage);
    }

    private static String changeSetSummary(Run<?, ?> run) {
        if (!(run instanceof RunWithSCM<?, ?> runWithScm)) {
            return "";
        }
        List<ChangeLogSet<? extends ChangeLogSet.Entry>> changeSets = runWithScm.getChangeSets();
        if (changeSets == null || changeSets.isEmpty()) {
            return "";
        }
        List<String> messages = new ArrayList<>();
        for (ChangeLogSet<? extends ChangeLogSet.Entry> changeSet : changeSets) {
            if (changeSet == null) {
                continue;
            }
            for (ChangeLogSet.Entry entry : changeSet) {
                if (entry == null) {
                    continue;
                }
                String normalizedEntry = normalizeSummary(entry.getMsg());
                if (!normalizedEntry.isEmpty()) {
                    messages.add(normalizedEntry);
                }
            }
        }
        if (messages.isEmpty()) {
            return "";
        }
        return normalizeSummary(String.join("; ", messages));
    }

    static String normalizeSummary(String rawText) {
        if (rawText == null) {
            return "";
        }
        String unified = rawText.replace("\r\n", "\n").replace('\r', '\n');
        String[] rawLines = unified.split("\n");
        List<String> lines = new ArrayList<>(rawLines.length);
        for (String rawLine : rawLines) {
            String trimmed = rawLine.trim();
            if (!trimmed.isEmpty()) {
                lines.add(trimmed);
            }
        }
        String normalized = String.join("; ", lines);
        if (normalized.codePointCount(0, normalized.length()) <= MAX_SUMMARY_CODE_POINTS) {
            return normalized;
        }
        int endIndex = normalized.offsetByCodePoints(0, MAX_SUMMARY_CODE_POINTS - 1);
        return normalized.substring(0, endIndex) + "\u2026";
    }
}
