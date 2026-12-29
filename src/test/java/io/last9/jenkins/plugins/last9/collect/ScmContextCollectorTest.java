package io.last9.jenkins.plugins.last9.collect;

import hudson.EnvVars;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.scm.ChangeLogSet;
import jenkins.scm.RunWithSCM;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ScmContextCollectorTest {

    private final ScmContextCollector collector = new ScmContextCollector();

    @Test
    public void capturesAllGitVariablesWhenPresent() throws Exception {
        Run<?, ?> run = mock(Run.class);
        TaskListener listener = mock(TaskListener.class);

        EnvVars env = new EnvVars();
        env.put("GIT_COMMIT", "abc123def456");
        env.put("GIT_BRANCH", "origin/main");
        env.put("GIT_URL", "https://github.com/acme/payments-api.git");
        env.put("GIT_AUTHOR_NAME", "Alice");
        when(run.getEnvironment(listener)).thenReturn(env);

        Map<String, String> attrs = collector.collect(run, listener);

        assertEquals("abc123def456", attrs.get("scm_commit_sha"));
        assertEquals("origin/main", attrs.get("scm_branch"));
        assertEquals("https://github.com/acme/payments-api.git", attrs.get("scm_url"));
        assertEquals("Alice", attrs.get("scm_author"));
    }

    @Test
    public void omitsAbsentGitVariables() throws Exception {
        Run<?, ?> run = mock(Run.class);
        TaskListener listener = mock(TaskListener.class);

        EnvVars env = new EnvVars();
        env.put("GIT_COMMIT", "abc123");
        // GIT_BRANCH, GIT_URL, GIT_AUTHOR_NAME absent
        when(run.getEnvironment(listener)).thenReturn(env);

        Map<String, String> attrs = collector.collect(run, listener);

        assertTrue(attrs.containsKey("scm_commit_sha"));
        assertFalse(attrs.containsKey("scm_branch"));
        assertFalse(attrs.containsKey("scm_url"));
        assertFalse(attrs.containsKey("scm_author"));
    }

    @Test
    public void omitsBlankGitVariables() throws Exception {
        Run<?, ?> run = mock(Run.class);
        TaskListener listener = mock(TaskListener.class);

        EnvVars env = new EnvVars();
        env.put("GIT_COMMIT", "   ");
        env.put("GIT_BRANCH", "");
        when(run.getEnvironment(listener)).thenReturn(env);

        Map<String, String> attrs = collector.collect(run, listener);

        assertFalse(attrs.containsKey("scm_commit_sha"));
        assertFalse(attrs.containsKey("scm_branch"));
    }

    @Test
    public void returnsEmptyMapWhenNoGitVarsSet() throws Exception {
        Run<?, ?> run = mock(Run.class);
        TaskListener listener = mock(TaskListener.class);
        when(run.getEnvironment(listener)).thenReturn(new EnvVars());

        Map<String, String> attrs = collector.collect(run, listener);

        assertTrue(attrs.isEmpty());
    }

    @Test
    public void degradesGracefullyWhenGetEnvironmentThrows() throws Exception {
        Run<?, ?> run = mock(Run.class);
        TaskListener listener = mock(TaskListener.class);
        when(run.getEnvironment(listener)).thenThrow(new RuntimeException("env unavailable"));

        Map<String, String> attrs = collector.collect(run, listener);

        // Should not throw — returns empty map
        assertNotNull(attrs);
        assertTrue(attrs.isEmpty());
    }

    @Test
    public void degradesGracefullyWhenGitPluginNotInstalled() throws Exception {
        Run<?, ?> run = mock(Run.class);
        TaskListener listener = mock(TaskListener.class);
        when(run.getEnvironment(listener)).thenThrow(new NoClassDefFoundError("hudson/plugins/git/GitSCM"));

        Map<String, String> attrs = collector.collect(run, listener);

        assertNotNull(attrs);
        assertTrue(attrs.isEmpty());
    }

    @Test
    public void normalizeSummaryCollapsesLinesAndTruncatesByCodePoints() {
        assertEquals("", ScmContextCollector.normalizeSummary(null));
        assertEquals("", ScmContextCollector.normalizeSummary("  \r\n\t\n "));
        assertEquals(
            "feat: deploy api; switch to pool v2; with canary",
            ScmContextCollector.normalizeSummary("feat: deploy api\r\n\r\n  switch to pool v2  \nwith canary")
        );

        String exact = "a".repeat(ScmContextCollector.MAX_SUMMARY_CODE_POINTS);
        assertEquals(exact, ScmContextCollector.normalizeSummary(exact));

        String overLength = "é".repeat(ScmContextCollector.MAX_SUMMARY_CODE_POINTS + 10);
        String truncated = ScmContextCollector.normalizeSummary(overLength);
        assertEquals(ScmContextCollector.MAX_SUMMARY_CODE_POINTS, truncated.codePointCount(0, truncated.length()));
        assertTrue(truncated.endsWith("\u2026"));
        assertEquals("é".repeat(ScmContextCollector.MAX_SUMMARY_CODE_POINTS - 1) + "\u2026", truncated);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void extractsSummaryFromChangeSetsAndPrefersOverEnvVars() throws Exception {
        Run<?, ?> run = mock(Run.class, withSettings().extraInterfaces(RunWithSCM.class));
        TaskListener listener = mock(TaskListener.class);

        EnvVars env = new EnvVars();
        env.put("CHANGE_TITLE", "PR title should lose to change set");
        env.put("GIT_COMMIT_MSG", "Commit msg should lose to change set");
        when(run.getEnvironment(listener)).thenReturn(env);

        ChangeLogSet.Entry first = mock(ChangeLogSet.Entry.class);
        when(first.getMsg()).thenReturn("feat: add retry\n\nwith backoff");
        ChangeLogSet.Entry second = mock(ChangeLogSet.Entry.class);
        when(second.getMsg()).thenReturn("fix: handle timeout");

        ChangeLogSet changeSet = mock(ChangeLogSet.class);
        when(changeSet.iterator()).thenAnswer(invocation -> List.of(first, second).iterator());
        when(((RunWithSCM) run).getChangeSets()).thenReturn(List.of(changeSet));

        Map<String, String> attrs = collector.collect(run, listener);

        assertEquals("feat: add retry; with backoff; fix: handle timeout", attrs.get("summary"));
    }

    @Test
    public void fallsBackToChangeTitleThenGitCommitMsg() throws Exception {
        Run<?, ?> runWithTitle = mock(Run.class);
        TaskListener listener = mock(TaskListener.class);
        EnvVars titleEnv = new EnvVars();
        titleEnv.put("CHANGE_TITLE", "Upgrade checkout service\n");
        titleEnv.put("GIT_COMMIT_MSG", "ignored when title present");
        when(runWithTitle.getEnvironment(listener)).thenReturn(titleEnv);

        assertEquals("Upgrade checkout service", collector.collect(runWithTitle, listener).get("summary"));

        Run<?, ?> runWithCommitMsg = mock(Run.class);
        EnvVars commitEnv = new EnvVars();
        commitEnv.put("GIT_COMMIT_MSG", "fix: pool leak\r\nDetails");
        when(runWithCommitMsg.getEnvironment(listener)).thenReturn(commitEnv);

        assertEquals("fix: pool leak; Details", collector.collect(runWithCommitMsg, listener).get("summary"));
    }

    @Test
    public void omitsSummaryWhenNoChangeSetOrEnvSummaryPresent() throws Exception {
        Run<?, ?> run = mock(Run.class);
        TaskListener listener = mock(TaskListener.class);
        when(run.getEnvironment(listener)).thenReturn(new EnvVars());

        Map<String, String> attrs = collector.collect(run, listener);

        assertFalse(attrs.containsKey("summary"));
    }
}
