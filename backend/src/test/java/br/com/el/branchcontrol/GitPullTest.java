package br.com.el.branchcontrol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class GitPullTest {
    @TempDir Path root;
    GitRunner runner = new GitRunner(30);
    Path repo;
    Path remote;
    GitService service;
    String git(Path path, String... args) { return runner.require(path,args).output().strip(); }
    void fixture() throws Exception {
        remote=Files.createDirectories(root.resolve("remote"));
        git(remote,"init","-q","--initial-branch=main");
        git(remote,"config","user.name","Fixture");git(remote,"config","user.email","fixture@example.invalid");
        git(remote,"config","core.hooksPath",root.resolve("no-hooks").toString());
        git(remote,"config","commit.gpgsign","false");
        Files.writeString(remote.resolve("file.txt"),"base");
        git(remote,"add",".");git(remote,"commit","-qm","feat(rhf): base");
        repo=root.resolve("local");git(root,"clone","-q",remote.toString(),repo.toString());
        git(repo,"config","core.hooksPath",root.resolve("no-hooks").toString());
        git(repo,"switch","-qc","other");
        service=new GitService(runner,new AppProperties(root.resolve("logs").toString(),"America/Sao_Paulo",30));
    }
    String advanceRemote() throws Exception {
        Files.writeString(remote.resolve("file.txt"),"updated");
        git(remote,"commit","-qam","feat(rhf): atualizar");return git(remote,"rev-parse","HEAD");
    }
    @Test void updatesSelectedLocalBranchAndRestoresActiveBranch() throws Exception {
        fixture();String expected=advanceRemote();String before=git(repo,"rev-parse","HEAD");
        var view=service.pull(repo.toString(),"refs/heads/main");
        assertEquals("other",view.currentBranch());assertEquals(before,view.head());
        assertEquals(expected,git(repo,"rev-parse","main"));
    }
    @Test void divergenceRefusesMergeAndRestoresActiveBranch() throws Exception {
        fixture();advanceRemote();
        git(repo,"config","user.name","Fixture");git(repo,"config","user.email","fixture@example.invalid");
        git(repo,"config","commit.gpgsign","false");git(repo,"switch","main");
        Files.writeString(repo.resolve("local.txt"),"local");git(repo,"add",".");git(repo,"commit","-qm","feat(rhf): local");
        String head=git(repo,"rev-parse","HEAD");git(repo,"switch","other");
        assertThrows(AppException.class,()->service.pull(repo.toString(),"main"));
        assertEquals("other",git(repo,"branch","--show-current"));assertEquals(head,git(repo,"rev-parse","main"));
        assertEquals("",service.operation(repo));
    }
    @Test void remoteSelectionFetchesWithoutSwitchingBranches() throws Exception {
        fixture();String expected=advanceRemote();String local=git(repo,"rev-parse","main");
        service.pull(repo.toString(),"refs/remotes/origin/main");
        assertEquals(expected,git(repo,"rev-parse","origin/main"));assertEquals(local,git(repo,"rev-parse","main"));
        assertEquals("other",git(repo,"branch","--show-current"));
    }
    @Test void refusesDirtyCheckoutAndMissingUpstream() throws Exception {
        fixture();
        assertThrows(AppException.class,()->service.pull(repo.toString(),"other"));
        Files.writeString(repo.resolve("file.txt"),"unsaved");
        assertThrows(AppException.class,()->service.pull(repo.toString(),"main"));
        assertEquals("unsaved",Files.readString(repo.resolve("file.txt")));
        assertEquals("other",git(repo,"branch","--show-current"));
    }
}
