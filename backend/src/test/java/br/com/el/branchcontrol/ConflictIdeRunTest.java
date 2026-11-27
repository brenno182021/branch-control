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
