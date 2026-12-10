package br.com.el.branchcontrol;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static br.com.el.branchcontrol.Models.*;

/** Builds the net patch of exactly the selected commits, without touching the real checkout. */
final class CombinedCommitBuilder {
    private final GitRunner runner;
    CombinedCommitBuilder(GitRunner runner) { this.runner=runner; }
    Commit build(Path repository, Path sandbox, List<Commit> selection) throws java.io.IOException {
        if(selection.isEmpty())throw AppException.bad("Selecione ao menos um commit para a aplicação conjunta.");
        String base=runner.require(repository,"rev-parse",selection.get(0).hash()+"^").output().strip();
        Files.createDirectories(sandbox);
        runner.require(sandbox,"init","--quiet");
        // Read the original objects through an alternate store, without copying or changing refs.
        String objects=runner.require(repository,"rev-parse","--path-format=absolute","--git-path","objects").output().strip();
        if(objects.contains("\n") || objects.contains("\r"))throw AppException.bad("Caminho de objetos Git inválido.");
        Path alternates=sandbox.resolve(".git/objects/info/alternates");
        Files.createDirectories(alternates.getParent());
        Files.writeString(alternates,objects.replace('\\','/')+"\n",java.nio.charset.StandardCharsets.UTF_8);
        runner.require(sandbox,"config","user.name",runner.require(repository,"config","user.name").output().strip());
        runner.require(sandbox,"config","user.email",runner.require(repository,"config","user.email").output().strip());
        runner.require(sandbox,"config","core.hooksPath",sandbox.getParent().resolve("no-hooks").toString());
        runner.require(sandbox,"config","commit.gpgsign","false");
        runner.require(sandbox,"config","core.autocrlf","false");
        runner.require(sandbox,"checkout","--detach",base);
        for(Commit commit:selection) {
            var result=runner.run(sandbox,"cherry-pick","--no-gpg-sign","--allow-empty",commit.hash());
            if(result.code()!=0)throw AppException.conflict("Não foi possível juntar a seleção: o commit "+commit.hash()+" não pôde ser reconstruído. Verifique se faltam dependências na seleção ou mantenha a aplicação individual. O checkout original foi preservado. Detalhes: "+result.combined().strip());
        }
        runner.require(sandbox,"reset","--soft",base);
        StringBuilder message=new StringBuilder("Aplicação conjunta de "+selection.size()+" commits\n\nCommits de origem (na ordem de aplicação):\n");
        for(int i=0;i<selection.size();i++)message.append(i+1).append(". ").append(selection.get(i).hash()).append(" ").append(selection.get(i).message()).append('\n');
        Path messageFile=sandbox.resolve(".git").resolve("branch-control-message.txt");
        Files.writeString(messageFile,message.toString(),java.nio.charset.StandardCharsets.UTF_8);
        runner.require(sandbox,"commit","--allow-empty","--no-gpg-sign","-F",messageFile.toString());
        String hash=runner.require(sandbox,"rev-parse","HEAD").output().strip();
        // Import objects and pin the source for audit/retry, without changing the active branch or FETCH_HEAD.
        Path bundle=sandbox.resolve(".git").resolve("branch-control-combined.bundle");
        runner.require(sandbox,"bundle","create",bundle.toString(),"HEAD","^"+base);
        runner.require(repository,"bundle","unbundle",bundle.toString());
        runner.require(repository,"update-ref","refs/branch-control/combined/"+hash,hash);
        return new Commit(hash,Instant.now().toString(),message.toString().strip());
    }
}
