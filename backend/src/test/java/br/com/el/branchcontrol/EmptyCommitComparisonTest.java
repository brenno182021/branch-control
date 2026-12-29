package br.com.el.branchcontrol;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;

class EmptyCommitComparisonTest {
    private record Fixture(Path repo,GitRunner runner,GitService service) implements AutoCloseable {
        String git(String...args){return runner.require(repo,args).output().strip();}
        Models.Plan preview(){return service.prepare(repo.toString(),"source","target",LocalDate.of(2099,12,31));}
        public void close() throws Exception {
            try(var paths=Files.walk(repo.getParent())){for(Path path:paths.sorted(Comparator.reverseOrder()).toList()){path.toFile().setWritable(true);Files.delete(path);}}
        }
    }
    private Fixture fixture() throws Exception {
        Path root=Files.createTempDirectory("empty-comparison-");Path repo=Files.createDirectory(root.resolve("repo")).toRealPath();
        GitRunner runner=new GitRunner(30);
        Fixture f=new Fixture(repo,runner,new GitService(runner,new AppProperties(root.resolve("logs").toString(),"America/Sao_Paulo",30)));
        f.git("init","-q","--initial-branch=target");f.git("config","user.name","Test");f.git("config","user.email","test@example.invalid");
        f.git("config","commit.gpgsign","false");f.git("config","core.autocrlf","false");f.git("config","core.hooksPath",root.resolve("no-hooks").toString());
        Files.writeString(repo.resolve("file.txt"),"base\n");f.git("add",".");f.git("commit","-qm","base");
        return f;
    }
    @Test void equivalentEmptyCommitHasTheSameResultInExecutionAndPreview() throws Exception {
        try(Fixture f=fixture()) {
            f.git("switch","-qc","source");f.git("commit","--allow-empty","-qm","source empty");String source=f.git("rev-parse","HEAD");
            f.git("switch","target");
            check(f.service().pickState(f.repo(),source,"HEAD").equals("PENDING"),"unapplied empty commit was hidden");
            check(f.preview().commits().size()==1,"unapplied empty commit absent from preview");
            f.git("commit","--allow-empty","-qm","target empty");
            check(f.service().pickState(f.repo(),source,"HEAD").equals("EQUIVALENT"),"empty equivalent not recognized during execution");
            check(f.preview().commits().isEmpty(),"empty equivalent reappeared in preview");
            String imported=f.service().exportText(new Models.Plan("old",f.repo().toString(),"refs/heads/source","target",source,f.git("rev-parse","HEAD"),"2099-12-31","America/Sao_Paulo","",List.of(f.service().readCommit(f.repo(),source))),List.of(source));
            check(f.service().importText(f.repo().toString(),"target",imported).commits().isEmpty(),"empty equivalent reappeared via TXT");
        }
    }
    @Test void emptyConflictResolutionIsVerifiedByItsActualResultHash() throws Exception {
        try(Fixture f=fixture()) {
            f.git("switch","-qc","source");Files.writeString(f.repo().resolve("file.txt"),"origin\n");f.git("commit","-qam","origin");String source=f.git("rev-parse","HEAD");
            f.git("switch","target");Files.writeString(f.repo().resolve("file.txt"),"destination\n");f.git("commit","-qam","destination");String before=f.git("rev-parse","HEAD");
            check(f.runner().run(f.repo(),"cherry-pick",source).code()!=0,"expected conflict");
            f.git("checkout","--ours","--","file.txt");f.git("add","file.txt");
            f.runner().require(f.repo(),Map.of("GIT_EDITOR","true"),"commit","--allow-empty","--no-edit","--no-gpg-sign");
            String result=f.git("rev-parse","HEAD");
            check(f.git("diff",before,result).isEmpty(),"resolution should contain no changed files");
            var candidate=f.service().readCommit(f.repo(),source);
            var comparison=new GitAppliedHistory(f.runner());
            check(comparison.pending(f.repo(),result,List.of(candidate),Map.of(result,Set.of(source))).isEmpty(),"empty resolution reappeared");
            check(comparison.pending(f.repo(),before,List.of(candidate),Map.of(result,Set.of(source))).size()==1,"empty resolution trusted in another target");
        }
    }
    private static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    public static void main(String[] args) throws Exception {
        var tests=new EmptyCommitComparisonTest();tests.equivalentEmptyCommitHasTheSameResultInExecutionAndPreview();tests.emptyConflictResolutionIsVerifiedByItsActualResultHash();
        System.out.println("PASS: unmatched empty commits, equivalent empty commits, TXT import and empty conflict resolution");
    }
}
