package br.com.el.branchcontrol;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static br.com.el.branchcontrol.Models.*;
import static org.junit.jupiter.api.Assertions.*;

class ConflictIdeRunTest {
    @TempDir Path root;
    Path repo;
    GitRunner runner;
    GitService git;
    AppProperties properties;
    ExecutionStore store;
    EnvironmentStore environments;
    JdbcTemplate jdbc;
    Actor owner,reader;
    Plan plan;
    String conflictHash,head,id;
    RunService jobs;
    LocalIdeService ide;
    AtomicInteger launches=new AtomicInteger();

    @BeforeEach void fixture() throws Exception {
        repo=Files.createDirectories(root.resolve("repo with spaces & !" )).toRealPath();
        runner=new GitRunner(30);properties=new AppProperties(root.resolve("logs").toString(),"America/Sao_Paulo",30);
        git=new GitService(runner,properties);
        command("init","-q","--initial-branch=destino");
        command("config","user.name","Fixture");command("config","user.email","fixture@example.invalid");
        command("config","core.hooksPath",root.resolve("no-hooks").toString());
        command("config","commit.gpgsign","false");command("config","core.autocrlf","false");
        commit("base");command("switch","-q","-c","origem");conflictHash=commit("source");command("switch","-q","destino");head=commit("target");
        var db=new TestDatabase();jdbc=new JdbcTemplate(db.source);store=new ExecutionStore(db.source);
        owner=new Actor(UUID.randomUUID().toString(),"owner",Groups.USER);reader=new Actor(UUID.randomUUID().toString(),"reader",Groups.USER);
        for(var actor:List.of(owner,reader))jdbc.update("INSERT INTO bc_user(id,username,name,password_hash,user_group,enabled,revision,created_at,updated_at) VALUES(CAST(? AS uuid),?,?,?,'USER',true,1,current_timestamp,current_timestamp)",
                actor.userId(),actor.username(),actor.username(),"$2a$04$"+"a".repeat(53));
        environments=new EnvironmentStore(db.source,git);
        var env=environments.save(null,new EnvironmentStore.Change("IDE fixture",repo.toString(),List.of("origem","destino"),List.copyOf(Permissions.ALL),List.of(owner.userId(),reader.userId()),true),new Actor("admin","admin",Groups.ADM));
        plan=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(env.id(),env.revision());
        assertNotEquals(0,runner.run(repo,"cherry-pick",conflictHash).code());
        Path executable=Files.writeString(root.resolve("Code.exe"),"test only; never executed");
        ide=new LocalIdeService(new IdeProperties(true,executable.toString(),"","",""),new IdeLauncher(()->true,(command,directory)->{
            assertTrue(git.lock(repo).isHeldByCurrentThread());
            assertEquals(repo,directory);launches.incrementAndGet();
        }));
        id=snapshot("CONFLICT",false);jobs=new RunService(git,properties,store,environments);
    }
    @AfterEach void close(){if(jobs!=null)jobs.close();}
    @Test void emptyResolutionIsNotListedAgainAfterKeepingDestination() throws Exception {
        var file=jobs.mergeFiles(id,owner).get(0);
        RunView done=jobs.resolveMerge(id,owner,new RunService.MergeChoice(file.path(),file.version(),Collections.nCopies(file.hunks().size(),"left")));
        assertEquals("COMPLETED",done.state());
        String result=done.commits().get(0).newHash();
        assertEquals("",command("diff",head,result));
        Plan raw=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        assertTrue(jobs.excludeVerifiedApplications(raw,owner).commits().isEmpty());
        jobs.close();jobs=new RunService(git,properties,store,environments);
        assertTrue(jobs.excludeVerifiedApplications(raw,owner).commits().isEmpty());
    }
    @Test void newPreviewExcludesResolvedApplicationsOnlyWhenTheirResultIsInTargetHistory() throws Exception {
        String originalTarget=head;
        var file=jobs.mergeFiles(id,owner).get(0);
        RunView done=jobs.resolveMerge(id,owner,new RunService.MergeChoice(file.path(),file.version(),Collections.nCopies(file.hunks().size(),"right")));
        assertEquals("COMPLETED",done.state());
        Plan raw=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        assertTrue(raw.commits().stream().anyMatch(commit->commit.hash().equals(conflictHash)));
        assertTrue(jobs.excludeVerifiedApplications(raw,owner).commits().isEmpty());
        jobs.close();jobs=new RunService(git,properties,store,environments);
        assertTrue(jobs.excludeVerifiedApplications(raw,owner).commits().isEmpty());
        command("reset","--hard",originalTarget);
        Plan reset=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        assertTrue(jobs.excludeVerifiedApplications(reset,owner).commits().stream().anyMatch(commit->commit.hash().equals(conflictHash)));
    }
    @Test void automaticRightResolvesTheSequenceAsSeparateCommits() throws Exception { automaticSequence("right"); }
    @Test void automaticLeftPreservesNonConflictingChangesAndSeparateCommits() throws Exception { automaticSequence("left"); }
    @Test void automaticSequenceContinuesAcrossFilesAddedOnBothBranches() throws Exception {
        command("cherry-pick","--abort");command("switch","origem");
        List<String> selected=new ArrayList<>();selected.add(conflictHash);
        for(String file:List.of("second.txt","third.txt")) {
            Files.writeString(repo.resolve(file),"origin "+file+"\n");command("add",file);command("commit","-qm","source "+file);
            selected.add(command("rev-parse","HEAD"));
        }
        command("switch","destino");
        for(String file:List.of("second.txt","third.txt"))Files.writeString(repo.resolve(file),"destination "+file+"\n");
        command("add","second.txt","third.txt");command("commit","-qm","target additions");
        String before=command("rev-parse","HEAD");
        plan=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        Actor admin=new Actor(owner.userId(),owner.username(),Groups.ADM);
        RunView current=jobs.start(plan,selected,false,admin);current=awaitStopped(current.id(),admin);
        jobs.acceptSequence(current.id(),admin,"right");
        current=awaitAutomaticStopped(current.id(),admin);
        assertEquals("COMPLETED",current.state());
        assertTrue(current.commits().stream().allMatch(commit->commit.state().equals("APPLIED")));
        assertEquals("3",command("rev-list","--count",before+"..HEAD"));
        for(String file:List.of("second.txt","third.txt"))assertEquals("origin "+file+"\n",Files.readString(repo.resolve(file)));
    }
    private void automaticSequence(String side) throws Exception {
        command("cherry-pick","--abort");command("switch","origem");
        Files.writeString(repo.resolve("second.txt"),"base second\n");command("add","second.txt");command("commit","-qm","second base");
        String secondBase=command("rev-parse","HEAD");
        Files.writeString(repo.resolve("second.txt"),"source second\n");
        Files.writeString(repo.resolve("clean.txt"),"non-conflicting source content\n");
        command("add","second.txt","clean.txt");command("commit","-qm","second selected");
        String second=command("rev-parse","HEAD");command("switch","destino");command("cherry-pick",secondBase);
        Files.writeString(repo.resolve("second.txt"),"target second\n");command("add","second.txt");command("commit","-qm","target second");
        String targetHead=command("rev-parse","HEAD");
        plan=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        Actor admin=new Actor(owner.userId(),owner.username(),Groups.ADM);
        RunView current=jobs.start(plan,List.of(conflictHash,second),false,admin);
        current=awaitStopped(current.id(),admin);
        assertEquals("CONFLICT",current.state());
        jobs.acceptSequence(current.id(),admin,side);
        current=awaitAutomaticStopped(current.id(),admin);
        assertEquals("COMPLETED",current.state());
        assertTrue(current.commits().stream().allMatch(c->c.state().equals("APPLIED")));
        assertEquals("2",command("rev-list","--count",targetHead+"..HEAD"));
        assertEquals(side.equals("left")?"target\n":"source\n",Files.readString(repo.resolve("conflict.txt")));
        assertEquals(side.equals("left")?"target second\n":"source second\n",Files.readString(repo.resolve("second.txt")));
        assertEquals("non-conflicting source content\n",Files.readString(repo.resolve("clean.txt")));
        assertEquals("",git.operation(repo));
    }
    private RunView awaitAutomaticStopped(String runId,Actor actor) throws Exception {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while(System.nanoTime()<deadline) {
            RunView current=jobs.get(runId,actor);
            if(List.of("COMPLETED","FAILED").contains(current.state())) return current;
            if(current.state().equals("CONFLICT") && current.lines().stream().anyMatch(line->line.contains("Resolução automática interrompida:")))return current;
            Thread.sleep(20);
        }
        throw new AssertionError("A resolução automática não terminou no prazo.");
    }
    @Test void automaticSequenceRejectsInvalidSideAndAnotherOwner() {
        assertEquals(400,assertThrows(AppException.class,()->jobs.acceptSequence(id,owner,"both")).status());
        assertEquals(404,assertThrows(AppException.class,()->jobs.acceptSequence(id,reader,"right")).status());
        assertEquals(conflictHash,command("rev-parse","CHERRY_PICK_HEAD"));
    }
    @Test void automaticSequenceStopsAtAnUnsupportedConflictWithoutDiscardingAppliedCommits() throws Exception {
        command("cherry-pick","--abort");command("switch","origem");
        command("config","core.symlinks","false");
        Files.writeString(repo.resolve("added.txt"),"link-target");command("add","added.txt");
        String linkBlob=command("hash-object","-w","added.txt");
        command("update-index","--cacheinfo","120000,"+linkBlob+",added.txt");command("commit","-qm","source symbolic link");
        String second=command("rev-parse","HEAD");command("switch","destino");
        Files.writeString(repo.resolve("added.txt"),"target addition\n");command("add","added.txt");command("commit","-qm","target addition");
        String before=command("rev-parse","HEAD");
        plan=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        Actor admin=new Actor(owner.userId(),owner.username(),Groups.ADM);
        RunView current=jobs.start(plan,List.of(conflictHash,second),false,admin);
        current=awaitStopped(current.id(),admin);
        jobs.acceptSequence(current.id(),admin,"right");
        current=awaitAutomaticStopped(current.id(),admin);
        assertEquals("CONFLICT",current.state());assertEquals("APPLIED",current.commits().get(0).state());
        assertEquals(second,command("rev-parse","CHERRY_PICK_HEAD"));
        assertEquals("1",command("rev-list","--count",before+"..HEAD"));
        assertEquals("source\n",Files.readString(repo.resolve("conflict.txt")));
        assertTrue(jobs.mergeFiles(current.id(),admin).stream().anyMatch(file->!file.unsupported().isEmpty()));
        Files.writeString(repo.resolve("unrelated-untracked.txt"),"preserve local file\n");
        RunView cancelled=jobs.abortMerge(current.id(),admin);
        assertEquals("INTERRUPTED",cancelled.state());
        assertEquals(before,command("rev-parse","HEAD"));
        assertEquals("target\n",Files.readString(repo.resolve("conflict.txt")));
        assertEquals("target addition\n",Files.readString(repo.resolve("added.txt")));
        assertEquals("preserve local file\n",Files.readString(repo.resolve("unrelated-untracked.txt")));
        assertEquals("",git.operation(repo));
        assertTrue(cancelled.commits().stream().allMatch(commit->commit.state().equals("PENDING") && commit.newHash().isEmpty()));
        assertEquals(409,assertThrows(AppException.class,()->jobs.pushPreview(cancelled.id(),admin)).status());
        assertEquals(409,assertThrows(AppException.class,()->jobs.push(cancelled.id(),before,admin)).status());
        jobs.close();jobs=new RunService(git,properties,store,environments);
        assertEquals(409,assertThrows(AppException.class,()->jobs.pushPreview(cancelled.id(),admin)).status());
    }
    @Test void individualApplicationResumesAndExposesTheNextConflict() throws Exception {
        command("cherry-pick","--abort");command("switch","origem");
        Files.writeString(repo.resolve("second.txt"),"base second\n");command("add","second.txt");command("commit","-qm","second base");
        String secondBase=command("rev-parse","HEAD");
        Files.writeString(repo.resolve("second.txt"),"source second\n");command("add","second.txt");command("commit","-qm","second selected");
        String second=command("rev-parse","HEAD");command("switch","destino");
        command("cherry-pick",secondBase);
        Files.writeString(repo.resolve("second.txt"),"target second\n");command("add","second.txt");command("commit","-qm","target second");
        String targetHead=command("rev-parse","HEAD");
        plan=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        Actor admin=new Actor(owner.userId(),owner.username(),Groups.ADM);
        RunView current=jobs.start(plan,List.of(conflictHash,second),false,admin);
        current=awaitStopped(current.id(),admin);
        assertEquals("CONFLICT",current.state());
        assertEquals(conflictHash,current.commits().stream().filter(c->c.state().equals("CONFLICT")).findFirst().orElseThrow().hash());
        var firstFile=jobs.mergeFiles(current.id(),admin).get(0);
        jobs.resolveMerge(current.id(),admin,new RunService.MergeChoice(firstFile.path(),firstFile.version(),Collections.nCopies(firstFile.hunks().size(),"right")));
        current=awaitStopped(current.id(),admin);
        assertEquals("CONFLICT",current.state());assertEquals("APPLIED",current.commits().get(0).state());
        assertEquals(second,current.commits().stream().filter(c->c.state().equals("CONFLICT")).findFirst().orElseThrow().hash());
        var secondFile=jobs.mergeFiles(current.id(),admin).get(0);
        assertEquals("second.txt",secondFile.path());
        jobs.resolveMerge(current.id(),admin,new RunService.MergeChoice(secondFile.path(),secondFile.version(),Collections.nCopies(secondFile.hunks().size(),"right")));
        current=awaitStopped(current.id(),admin);
        assertEquals("COMPLETED",current.state());
        assertTrue(current.commits().stream().allMatch(c->c.state().equals("APPLIED")));
        assertEquals("2",command("rev-list","--count",targetHead+"..HEAD"));
        assertEquals("source\n",Files.readString(repo.resolve("conflict.txt")));
        assertEquals("source second\n",Files.readString(repo.resolve("second.txt")));
        assertEquals("",git.operation(repo));
    }
    private RunView awaitStopped(String runId,Actor actor) throws Exception {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while(System.nanoTime()<deadline) {
            RunView current=jobs.get(runId,actor);
            if(!List.of("QUEUED","RUNNING").contains(current.state()))return current;
            Thread.sleep(20);
        }
        throw new AssertionError("A execução não terminou no prazo.");
    }
    @Test void combinedPreparationFailureIsReturnedAsVisibleExecution() throws Exception {
        command("cherry-pick","--abort");command("switch","origem");
        commit("omitted dependency");String last=commit("last selected");
        command("switch","destino");
        plan=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        Actor admin=new Actor(owner.userId(),owner.username(),Groups.ADM);
        RunView failed=jobs.startCombined(plan,List.of(conflictHash,last),admin);
        assertEquals("FAILED",failed.state());
        assertEquals(2,failed.commits().size());
        assertTrue(failed.lines().stream().anyMatch(line->line.contains("PREPARACAO_CONJUNTA_FALHOU:")));
        assertTrue(jobs.get(failed.id(),admin).lines().stream().anyMatch(line->line.contains(last)));
        assertEquals(head,command("rev-parse","HEAD"));assertEquals("",git.operation(repo));
        assertEquals("",command("status","--porcelain"));
    }
    String command(String...args){return runner.require(repo,args).output().strip();}
    String commit(String contents) throws Exception {
        Files.writeString(repo.resolve("conflict.txt"),contents+"\n");command("add","conflict.txt");command("commit","-qm",contents);return command("rev-parse","HEAD");
    }
    String snapshot(String state,boolean simulation) {
        return snapshot(state,simulation,owner);
    }
    String snapshot(String state,boolean simulation,Actor responsible) {
        String runId=UUID.randomUUID().toString(),now=Instant.now().toString();
        var run=new RunView(runId,state,simulation,repo.toString(),plan.sourceBranch(),plan.targetBranch(),now,now,"unused.log",
                List.of(new CommitProgress(conflictHash,"source","CONFLICT","")),List.of(),responsible,plan.id(),plan.environmentId(),"IDE fixture");
        store.save(new RunService.StoredExecution(plan,run));return runId;
    }
    @Test void resolvesTextConflictAndStagesOnlySelectedFile() throws Exception {
        var file=jobs.mergeFiles(id,owner).get(0);
        assertEquals("target\n",file.hunks().get(0).left());
        assertEquals("source\n",file.hunks().get(0).right());
        assertEquals(404,assertThrows(AppException.class,()->jobs.resolveMerge(id,reader,new RunService.MergeChoice(file.path(),file.version(),List.of("right")))).status());
        assertEquals(409,assertThrows(AppException.class,()->jobs.resolveMerge(id,owner,new RunService.MergeChoice("../outside",file.version(),List.of("right")))).status());
        Files.writeString(repo.resolve("unrelated.txt"),"untouched");
        var completed=jobs.resolveMerge(id,owner,new RunService.MergeChoice(file.path(),file.version(),List.of("right")));
        assertEquals("COMPLETED",completed.state());
        assertEquals("APPLIED",completed.commits().get(0).state());
        assertEquals(command("rev-parse","HEAD"),completed.commits().get(0).newHash());
        assertEquals("source\n",Files.readString(repo.resolve(file.path())));
        assertEquals("",command("diff","--name-only","--diff-filter=U"));
        assertEquals("",command("diff","--cached","--name-only"));
        assertNotEquals(0,runner.run(repo,"rev-parse","--verify","CHERRY_PICK_HEAD").code());
        assertEquals("untouched",Files.readString(repo.resolve("unrelated.txt")));
    }
    @Test void acceptingLeftContinuesEvenWhenResolutionIsEmpty() throws Exception {
        var file=jobs.mergeFiles(id,owner).get(0);
        var completed=jobs.resolveMerge(id,owner,new RunService.MergeChoice(file.path(),file.version(),List.of("left")));
        assertEquals("COMPLETED",completed.state());
        assertEquals("target\n",Files.readString(repo.resolve("conflict.txt")));
        assertNotEquals(head,command("rev-parse","HEAD"));
        assertNotEquals(0,runner.run(repo,"rev-parse","--verify","CHERRY_PICK_HEAD").code());
    }
    @Test void waitsUntilAllFilesAreResolvedBeforeContinuing() throws Exception {
        command("cherry-pick","--abort");
        command("switch","-q","origem");
        Files.writeString(repo.resolve("second.txt"),"source second\n");command("add","second.txt");command("commit","-qm","second source");
        command("switch","-q","destino");
        Files.writeString(repo.resolve("second.txt"),"target second\n");command("add","second.txt");command("commit","-qm","second target");
        head=command("rev-parse","HEAD");
        // Create a single commit that changes both files relative to the base.
        command("switch","-q","origem");command("reset","--soft",conflictHash+"^");command("commit","-qm","both source");
        conflictHash=command("rev-parse","HEAD");command("switch","-q","destino");
        plan=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        assertNotEquals(0,runner.run(repo,"cherry-pick",conflictHash).code());
        id=snapshot("CONFLICT",false);jobs.close();jobs=new RunService(git,properties,store,environments);
        var files=jobs.mergeFiles(id,owner);assertEquals(2,files.size());
        var first=files.get(0);
        assertEquals("CONFLICT",jobs.resolveMerge(id,owner,new RunService.MergeChoice(first.path(),first.version(),List.of("right"))).state());
        assertEquals(head,command("rev-parse","HEAD"));
        var last=files.get(1);
        assertEquals("COMPLETED",jobs.resolveMerge(id,owner,new RunService.MergeChoice(last.path(),last.version(),List.of("right"))).state());
    }
    @Test void resumesOnlyOriginallySelectedPendingCommits() throws Exception {
        command("cherry-pick","--abort");command("switch","-q","origem");
        Files.writeString(repo.resolve("pending.txt"),"pending selected\n");command("add","pending.txt");command("commit","-qm","pending selected");
        String pendingHash=command("rev-parse","HEAD");
        Files.writeString(repo.resolve("not-selected.txt"),"not selected\n");command("add","not-selected.txt");command("commit","-qm","not selected");
        command("switch","-q","destino");
        plan=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        assertNotEquals(0,runner.run(repo,"cherry-pick",conflictHash).code());
        id=UUID.randomUUID().toString();String now=Instant.now().toString();
        store.save(new RunService.StoredExecution(plan,new RunView(id,"CONFLICT",false,repo.toString(),plan.sourceBranch(),plan.targetBranch(),now,now,"unused.log",
                List.of(new CommitProgress(conflictHash,"source","CONFLICT",""),new CommitProgress(pendingHash,"pending selected","PENDING","")),
                List.of(),owner,plan.id(),plan.environmentId(),"IDE fixture")));
        jobs.close();jobs=new RunService(git,properties,store,environments);
        var file=jobs.mergeFiles(id,owner).get(0);
        jobs.resolveMerge(id,owner,new RunService.MergeChoice(file.path(),file.version(),List.of("right")));
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        RunView done;
        do { done=jobs.get(id,owner); if(List.of("QUEUED","RUNNING").contains(done.state()))Thread.sleep(20); else break; }
        while(System.nanoTime()<deadline);
        assertEquals("COMPLETED",done.state());assertEquals(2,done.commits().size());
        assertTrue(done.commits().stream().allMatch(c->c.state().equals("APPLIED")));
        assertEquals("pending selected\n",Files.readString(repo.resolve("pending.txt")));
        assertFalse(Files.exists(repo.resolve("not-selected.txt")));
    }
    @Test void resolvedStagedConflictCanBeRecoveredWithoutListingAgain() throws Exception {
        Files.writeString(repo.resolve("conflict.txt"),"source\n");command("add","conflict.txt");
        assertTrue(jobs.mergeFiles(id,owner).isEmpty());
        assertEquals(404,assertThrows(AppException.class,()->jobs.continueMerge(id,reader)).status());
        var completed=jobs.continueMerge(id,owner);
        assertEquals("COMPLETED",completed.state());
        assertEquals("APPLIED",completed.commits().get(0).state());
        assertNotEquals(0,runner.run(repo,"rev-parse","--verify","CHERRY_PICK_HEAD").code());
    }
    @Test void recoveryRefusesUnresolvedFilesWithoutChangingHead() {
        assertEquals(409,assertThrows(AppException.class,()->jobs.continueMerge(id,owner)).status());
        assertEquals(head,command("rev-parse","HEAD"));
        assertEquals(conflictHash,command("rev-parse","CHERRY_PICK_HEAD"));
    }
    @Test void failedHistoricalRunWithActiveCherryPickCanBeRecovered() throws Exception {
        id=snapshot("FAILED",false);jobs.close();jobs=new RunService(git,properties,store,environments);
        Files.writeString(repo.resolve("conflict.txt"),"source\n");command("add","conflict.txt");
        assertTrue(jobs.mergeFiles(id,owner).isEmpty());
        assertEquals("COMPLETED",jobs.continueMerge(id,owner).state());
    }
    @Test void abortRestoresInitialHeadAndRetainsPendingSelection() throws Exception {
        String originalTarget=Files.readString(repo.resolve("conflict.txt"));
        assertTrue(originalTarget.contains("<<<<<<<"));
        var result=jobs.abortMerge(id,owner);
        assertEquals("INTERRUPTED",result.state());
        assertEquals("PENDING",result.commits().get(0).state());
        assertEquals(head,command("rev-parse","HEAD"));
        assertEquals("target\n",Files.readString(repo.resolve("conflict.txt")));
        assertEquals("",git.operation(repo));
        assertTrue(jobs.log(id,owner).contains("CANCELAMENTO SOLICITADO"));
        assertEquals(409,assertThrows(AppException.class,()->jobs.abortMerge(id,owner)).status());
    }
    @Test void abortRejectsAnotherOwnerAndReplacedCherryPick() throws Exception {
        assertEquals(404,assertThrows(AppException.class,()->jobs.abortMerge(id,reader)).status());
        assertEquals(conflictHash,command("rev-parse","CHERRY_PICK_HEAD"));
        command("cherry-pick","--abort");
        assertEquals(409,assertThrows(AppException.class,()->jobs.abortMerge(id,owner)).status());
        assertEquals(head,command("rev-parse","HEAD"));
    }
    @Test void abortAlsoWorksAfterAllFilesHaveBeenStaged() throws Exception {
        Files.writeString(repo.resolve("conflict.txt"),"source\n");command("add","conflict.txt");
        assertEquals("INTERRUPTED",jobs.abortMerge(id,owner).state());
        assertEquals("target\n",Files.readString(repo.resolve("conflict.txt")));
        assertEquals(head,command("rev-parse","HEAD"));
        assertEquals("",git.operation(repo));
    }
    @Test void jointExecutionCombinesOnlyRemainingSelectionAndRetainsUnselectedCandidates() throws Exception {
        command("cherry-pick","--abort");command("switch","-q","origem");
        String second=commit("source again");
        Files.writeString(repo.resolve("excluded.txt"),"not selected\n");command("add","excluded.txt");command("commit","-qm","not selected");
        String excluded=command("rev-parse","HEAD");command("switch","-q","destino");
        plan=git.prepare(repo.toString(),"origem","destino",LocalDate.now().plusDays(1)).inEnvironment(plan.environmentId(),plan.environmentRevision());
        assertNotEquals(0,runner.run(repo,"cherry-pick",conflictHash).code());
        id=UUID.randomUUID().toString();String now=Instant.now().toString();
        store.save(new RunService.StoredExecution(plan,new RunView(id,"CONFLICT",false,repo.toString(),plan.sourceBranch(),plan.targetBranch(),now,now,"unused.log",
                List.of(new CommitProgress(conflictHash,"source","CONFLICT",""),new CommitProgress(second,"source again","PENDING","")),
                List.of(),owner,plan.id(),plan.environmentId(),"IDE fixture")));
        jobs.close();jobs=new RunService(git,properties,store,environments);
        assertEquals(404,assertThrows(AppException.class,()->jobs.combineConflict(id,reader)).status());
        var combined=jobs.combineConflict(id,owner);
        assertNotEquals(id,combined.id());
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        do { combined=jobs.get(combined.id(),owner);if(combined.state().equals("RUNNING"))Thread.sleep(20);else break; }
        while(System.nanoTime()<deadline);
        assertEquals("CONFLICT",combined.state());assertEquals(1,combined.commits().size());
        assertTrue(combined.commits().get(0).message().contains(conflictHash));
        assertTrue(combined.commits().get(0).message().contains(second));
        assertFalse(combined.commits().get(0).message().contains(excluded));
        assertEquals("INTERRUPTED",jobs.get(id,owner).state());
        var file=jobs.mergeFiles(combined.id(),owner).get(0);
        assertEquals("source again\n",file.hunks().get(0).right());
        var completed=jobs.resolveMerge(combined.id(),owner,new RunService.MergeChoice(file.path(),file.version(),List.of("right")));
        assertEquals("COMPLETED",completed.state());
        assertEquals("1",command("rev-list","--count",head+"..HEAD"));
        assertEquals(List.of(excluded),jobs.remaining(combined.id(),owner).commits().stream().map(Commit::hash).toList());
        assertFalse(Files.exists(repo.resolve("excluded.txt")));
    }
    @Test void staleMergeCannotOverwriteExternalEdits() throws Exception {
        var file=jobs.mergeFiles(id,owner).get(0);
        Files.writeString(repo.resolve(file.path()),"external edit\n");
        assertEquals(409,assertThrows(AppException.class,()->jobs.resolveMerge(id,owner,new RunService.MergeChoice(file.path(),file.version(),List.of("left")))).status());
        assertEquals("external edit\n",Files.readString(repo.resolve(file.path())));
    }
    @Test void launchesOwnedCurrentConflictUnderRepoLockAndAuditsWithoutChangingGit() {
        assertTrue(jobs.ideOptions(id,owner,ide).available());
        String status=command("status","--porcelain");
        jobs.openIde(id,owner,"vscode",ide);
        assertEquals(1,launches.get());assertEquals(head,command("rev-parse","HEAD"));
        assertEquals(conflictHash,command("rev-parse","CHERRY_PICK_HEAD"));assertEquals(status,command("status","--porcelain"));
        assertTrue(jobs.log(id,owner).contains("IDE SOLICITADA: vscode por owner"));
        assertTrue(jobs.log(id,owner).contains("solicitação de abertura enviada"));
        var admin=new Actor(UUID.randomUUID().toString(),"admin",Groups.ADM);
        jdbc.update("INSERT INTO bc_user(id,username,name,password_hash,user_group,enabled,revision,created_at,updated_at) VALUES(CAST(? AS uuid),'admin','Admin',?,'ADM',true,1,current_timestamp,current_timestamp)",
                admin.userId(),"$2a$04$"+"a".repeat(53));
        jobs.openIde(id,admin,"vscode",ide);assertEquals(2,launches.get());
    }
    @Test void simulationsOtherOwnersAndFinishedRunsCannotLaunch() {
        assertEquals(404,assertThrows(AppException.class,()->jobs.openIde(id,reader,"vscode",ide)).status());
        String simulation=snapshot("CONFLICT",true),finished=snapshot("COMPLETED",false);
        jobs.close();jobs=new RunService(git,properties,store,environments);
        for(String denied:List.of(simulation,finished))assertEquals(409,assertThrows(AppException.class,()->jobs.openIde(denied,owner,"vscode",ide)).status());
        assertEquals(0,launches.get());
    }
    @Test void permissionAccountAndEnvironmentRevisionAreRechecked() {
        jdbc.update("DELETE FROM bc_environment_permission WHERE environment_id=CAST(? AS uuid) AND permission='APPLY'",plan.environmentId());
        assertEquals(403,assertThrows(AppException.class,()->jobs.openIde(id,owner,"vscode",ide)).status());
        jdbc.update("INSERT INTO bc_environment_permission VALUES(CAST(? AS uuid),'APPLY')",plan.environmentId());
        jdbc.update("UPDATE bc_user SET enabled=false WHERE id=CAST(? AS uuid)",owner.userId());
        assertEquals(403,assertThrows(AppException.class,()->jobs.openIde(id,owner,"vscode",ide)).status());
        jdbc.update("UPDATE bc_user SET enabled=true WHERE id=CAST(? AS uuid)",owner.userId());
        jdbc.update("UPDATE bc_environment SET revision=revision+1 WHERE id=CAST(? AS uuid)",plan.environmentId());
        assertEquals(409,assertThrows(AppException.class,()->jobs.openIde(id,owner,"vscode",ide)).status());
        assertEquals(0,launches.get());
    }
    @Test void abortedOrReplacedConflictAndChangedBranchOrHeadAreRejected() throws Exception {
        command("cherry-pick","--abort");
        assertEquals(409,assertThrows(AppException.class,()->jobs.openIde(id,owner,"vscode",ide)).status());
        command("switch","-q","origem");String other=commit("other source");command("switch","-q","destino");
        assertNotEquals(0,runner.run(repo,"cherry-pick",other).code());
        assertEquals(409,assertThrows(AppException.class,()->jobs.openIde(id,owner,"vscode",ide)).status());
        command("cherry-pick","--abort");command("switch","-q","-c","other-target");
        assertEquals(409,assertThrows(AppException.class,()->jobs.openIde(id,owner,"vscode",ide)).status());
        command("switch","-q","destino");commit("changed target");
        assertEquals(409,assertThrows(AppException.class,()->jobs.openIde(id,owner,"vscode",ide)).status());
        assertEquals(0,launches.get());
    }
    @Test void controllerRejectsRemoteOpeningEvenWithLocalHostAndForgedHeaders() {
        var controller=new LocalIdeController(jobs,ide,new NetworkPolicy(8087));
        var request=new org.springframework.mock.web.MockHttpServletRequest();
        request.setServerName("localhost");request.setRemoteAddr("100.64.4.5");request.addHeader("X-Forwarded-For","127.0.0.1");
        assertFalse(controller.options(id,null,request).available());
        assertEquals(403,assertThrows(AppException.class,()->controller.open(id,new LocalIdeController.OpenRequest("vscode"),null,request)).status());
        assertEquals(0,launches.get());
    }
    @Test void stagedResolutionCannotOfferOrOpenIdeBeforeCherryPickContinue() throws Exception {
        Files.writeString(repo.resolve("conflict.txt"),"resolved\n");command("add","conflict.txt");
        assertEquals(conflictHash,command("rev-parse","CHERRY_PICK_HEAD"));
        assertEquals(409,assertThrows(AppException.class,()->jobs.ideOptions(id,owner,ide)).status());
        assertEquals(409,assertThrows(AppException.class,()->jobs.openIde(id,owner,"vscode",ide)).status());
        var controller=new LocalIdeController(jobs,ide,new NetworkPolicy(8087));
        var request=new org.springframework.mock.web.MockHttpServletRequest();request.setRemoteAddr("127.0.0.1");request.setServerName("localhost");
        String now=Instant.now().toString();
        var principal=new LocalPrincipal(new UserModels.Account(owner.userId(),owner.username(),"Owner","unused",owner.group(),true,1,now,now));
        var auth=new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal,null,principal.getAuthorities());
        assertFalse(controller.options(id,auth,request).available());
        assertEquals(409,assertThrows(AppException.class,()->controller.open(id,new LocalIdeController.OpenRequest("vscode"),auth,request)).status());
        assertEquals(0,launches.get());
    }
    @Test void newerRealConflictSupersedesOldRecordEvenWithIdenticalGitTuple() {
        String newer=snapshot("CONFLICT",false,reader);
        jobs.close();jobs=new RunService(git,properties,store,environments);
        assertEquals(409,assertThrows(AppException.class,()->jobs.ideOptions(id,owner,ide)).status());
        assertEquals(409,assertThrows(AppException.class,()->jobs.openIde(id,owner,"vscode",ide)).status());
        assertTrue(jobs.ideOptions(newer,reader,ide).available());
        jobs.openIde(newer,reader,"vscode",ide);assertEquals(1,launches.get());
        assertFalse(jobs.log(id,owner).contains("IDE SOLICITADA"));
    }
}
