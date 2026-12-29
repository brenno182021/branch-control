package br.com.el.branchcontrol;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;

class AutomaticConflictResolverTest {
    private record Fixture(Path repo,GitRunner runner) implements AutoCloseable {
        String git(String...args){return runner.require(repo,args).output().strip();}
        void write(String name,String text) throws Exception {Files.writeString(repo.resolve(name),text);}
        String commit(String message){git("add","-A");git("commit","-qm",message);return git("rev-parse","HEAD");}
        void conflict(String hash){check(runner.run(repo,"cherry-pick",hash).code()!=0,"expected conflict");}
        void resolve(String side){new AutomaticConflictResolver(runner).resolve(repo,side,line->{});check(git("diff","--name-only","--diff-filter=U").isEmpty(),"unresolved files remain");}
        public void close() throws Exception {
            try(var files=Files.walk(repo.getParent())){for(Path file:files.sorted(Comparator.reverseOrder()).toList()){file.toFile().setWritable(true);Files.delete(file);}}
        }
    }
    private Fixture fixture() throws Exception {
        Path root=Files.createTempDirectory("automatic-conflict-");
        Fixture f=new Fixture(Files.createDirectory(root.resolve("repo")).toRealPath(),new GitRunner(30));
        f.git("init","-q","--initial-branch=target");f.git("config","user.name","Test");f.git("config","user.email","test@example.invalid");
        f.git("config","commit.gpgsign","false");f.git("config","core.autocrlf","false");f.git("config","core.symlinks","false");f.git("config","core.hooksPath",root.resolve("no-hooks").toString());
        f.write("base.txt","base\n");f.commit("base");return f;
    }
    private static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}

    @Test void resolvesFilesAddedOnBothBranches() throws Exception {
        for(String side:List.of("left","right"))try(Fixture f=fixture()) {
            f.git("switch","-qc","source");f.write("added.txt","origin\n");String source=f.commit("source addition");
            f.git("switch","target");f.write("added.txt","destination\n");f.commit("target addition");f.conflict(source);f.resolve(side);
            check(Files.readString(f.repo().resolve("added.txt")).equals(side.equals("right")?"origin\n":"destination\n"),"wrong addition selected");
        }
    }
    @Test void preservesAutomaticallyMergedText() throws Exception {
        for(String side:List.of("left","right"))try(Fixture f=fixture()) {
            List<String> base=new ArrayList<>();for(int i=0;i<40;i++)base.add("line "+i+"\n");
            f.write("text.txt",String.join("",base));f.commit("text base");f.git("switch","-qc","source");
            List<String> origin=new ArrayList<>(base);origin.set(4,"origin conflict\n");origin.set(34,"origin clean\n");
            f.write("text.txt",String.join("",origin));String source=f.commit("source text");f.git("switch","target");
            List<String> destination=new ArrayList<>(base);destination.set(4,"destination conflict\n");destination.set(20,"destination clean\n");
            f.write("text.txt",String.join("",destination));f.commit("target text");f.conflict(source);f.resolve(side);
            String result=Files.readString(f.repo().resolve("text.txt"));
            check(result.contains(side.equals("right")?"origin conflict":"destination conflict"),"wrong text side");
            check(result.contains("origin clean") && result.contains("destination clean"),"clean changes lost");
        }
    }
    @Test void resolvesBinaryFilesWithoutChangingBytes() throws Exception {
        for(String side:List.of("left","right"))try(Fixture f=fixture()) {
            Files.write(f.repo().resolve("binary.dat"),new byte[]{0,1});f.commit("binary base");f.git("switch","-qc","source");
            byte[] origin={0,2,(byte)255},destination={0,3,(byte)254};
            Files.write(f.repo().resolve("binary.dat"),origin);String source=f.commit("source binary");f.git("switch","target");
            Files.write(f.repo().resolve("binary.dat"),destination);f.commit("target binary");f.conflict(source);f.resolve(side);
            check(Arrays.equals(Files.readAllBytes(f.repo().resolve("binary.dat")),side.equals("right")?origin:destination),"binary bytes changed");
        }
    }
    @Test void resolvesBothDirectionsOfModifyDeleteConflicts() throws Exception {
        for(boolean originDeletes:List.of(true,false))for(String side:List.of("left","right"))try(Fixture f=fixture()) {
            f.write("deleted.txt","base\n");f.commit("deletion base");f.git("switch","-qc","source");
            if(originDeletes)Files.delete(f.repo().resolve("deleted.txt"));else f.write("deleted.txt","origin modified\n");
            String source=f.commit("source deletion or edit");f.git("switch","target");
            if(originDeletes)f.write("deleted.txt","destination modified\n");else Files.delete(f.repo().resolve("deleted.txt"));
            f.commit("target deletion or edit");f.conflict(source);f.resolve(side);
            boolean shouldExist=side.equals("right")?!originDeletes:originDeletes;
            check(Files.exists(f.repo().resolve("deleted.txt"))==shouldExist,"wrong deletion selected");
        }
    }
    @Test void resolvesRenameRenameConflicts() throws Exception {
        for(String side:List.of("left","right"))try(Fixture f=fixture()) {
            f.write("original.txt","same content\n");f.commit("rename base");f.git("switch","-qc","source");
            f.git("mv","original.txt","origin.txt");String source=f.commit("source rename");f.git("switch","target");
            f.git("mv","original.txt","destination.txt");f.commit("target rename");f.conflict(source);f.resolve(side);
            check(Files.exists(f.repo().resolve("origin.txt"))==side.equals("right"),"wrong source rename");
            check(Files.exists(f.repo().resolve("destination.txt"))==side.equals("left"),"wrong target rename");
            check(!Files.exists(f.repo().resolve("original.txt")),"original rename path retained");
        }
    }
    public static void main(String[] args) throws Exception {
        var tests=new AutomaticConflictResolverTest();tests.resolvesFilesAddedOnBothBranches();tests.preservesAutomaticallyMergedText();
        tests.resolvesBinaryFilesWithoutChangingBytes();tests.resolvesBothDirectionsOfModifyDeleteConflicts();tests.resolvesRenameRenameConflicts();
        System.out.println("PASS: additions, text, binary, modify/delete and rename/rename, both sides");
    }
}
