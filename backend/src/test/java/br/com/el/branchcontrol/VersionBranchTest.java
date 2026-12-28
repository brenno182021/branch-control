package br.com.el.branchcontrol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import static org.junit.jupiter.api.Assertions.*;

class VersionBranchTest {
    @TempDir Path root;
    GitRunner runner=new GitRunner(30);
    Path remote,repo;
    GitService service;
    String git(Path path,String...args) { return runner.require(path,args).output().strip(); }
    void fixture() throws Exception {
        remote=Files.createDirectories(root.resolve("remote"));
        git(remote,"init","-q","--initial-branch=main");
        git(remote,"config","user.name","Fixture");git(remote,"config","user.email","fixture@example.invalid");
        git(remote,"config","commit.gpgsign","false");git(remote,"config","core.hooksPath",root.resolve("no-hooks").toString());
        Files.writeString(remote.resolve("file.txt"),"base");git(remote,"add",".");git(remote,"commit","-qm","feat(rhf): base");
        git(remote,"branch","release/2026-12-01");git(remote,"branch","release/2026-02-28");
        repo=root.resolve("local");git(root,"clone","-q","--single-branch",remote.toString(),repo.toString());
        git(repo,"config","core.hooksPath",root.resolve("no-hooks").toString());
        service=new GitService(runner,new AppProperties(root.resolve("logs").toString(),"America/Sao_Paulo",30));
    }
    @Test void fetchesLatestDatedReleaseAndCreatesTodaysBranchAtItsExactHead() throws Exception {
        fixture();
        Files.writeString(remote.resolve("file.txt"),"new release");git(remote,"commit","-qam","feat(rhf): release");
        git(remote,"branch","release/2026-12-16");git(remote,"branch","release/2026-99-99");git(remote,"branch","release/latest");
        var preview=service.versionBranchPreview(repo.toString(),p->{});
        assertEquals("chore/rhf-versao-"+LocalDate.now(ZoneId.of("America/Sao_Paulo")).format(DateTimeFormatter.ofPattern("dd-MM")),preview.branch());
        assertEquals("refs/remotes/origin/release/2026-12-16",preview.release());
        assertEquals("main",git(repo,"branch","--show-current"));
        var created=service.createVersionBranch(repo.toString(),preview,p->{});
        assertEquals(preview.branch(),created.currentBranch());assertEquals(preview.releaseHead(),created.head());
        assertNotEquals(0,runner.run(repo,"rev-parse","--abbrev-ref","@{upstream}").code());
        assertThrows(AppException.class,()->service.createVersionBranch(repo.toString(),preview,p->{}));
    }
    @Test void refusesChangedPreviewAndDirtyCheckout() throws Exception {
        fixture();var preview=service.versionBranchPreview(repo.toString(),p->{});
        git(remote,"branch","release/2026-12-20");
        assertThrows(AppException.class,()->service.createVersionBranch(repo.toString(),preview,p->{}));
        assertEquals("main",git(repo,"branch","--show-current"));
        var updated=service.versionBranchPreview(repo.toString(),p->{});
        Files.writeString(repo.resolve("file.txt"),"unsaved");
        assertThrows(AppException.class,()->service.createVersionBranch(repo.toString(),updated,p->{}));
        assertEquals("unsaved",Files.readString(repo.resolve("file.txt")));
    }
    @Test void excludesDeletedReleasesAndRejectsMissingReleases() throws Exception {
        fixture();service.versionBranchPreview(repo.toString(),p->{});
        git(remote,"branch","-D","release/2026-12-01");
        assertEquals("refs/remotes/origin/release/2026-02-28",service.versionBranchPreview(repo.toString(),p->{}).release());
        git(remote,"branch","-D","release/2026-02-28");
        assertThrows(AppException.class,()->service.versionBranchPreview(repo.toString(),p->{}));
    }
    @Test void authorizationFailureDoesNotCreateOrSwitchBranch() throws Exception {
        fixture();var preview=service.versionBranchPreview(repo.toString(),p->{});
        assertThrows(AppException.class,()->service.createVersionBranch(repo.toString(),preview,p->{throw new AppException(403,"Denied");}));
        assertEquals("main",git(repo,"branch","--show-current"));
        assertNotEquals(0,runner.run(repo,"show-ref","--verify","refs/heads/"+preview.branch()).code());
    }
}
