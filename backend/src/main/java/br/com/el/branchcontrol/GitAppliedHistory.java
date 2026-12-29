package br.com.el.branchcontrol;

import java.nio.file.Path;
import java.util.*;
import br.com.el.branchcontrol.Models.Commit;

/** Read-only verification of existing execution results against the selected Git history. */
final class GitAppliedHistory {
    private final GitRunner runner;
    GitAppliedHistory(GitRunner runner) { this.runner=runner; }

    List<Commit> pending(Path repo,String target,List<Commit> candidates,Map<String,Set<String>> applications) {
        Set<String> applied=new HashSet<>();
        for(var entry:applications.entrySet()) {
            String result=entry.getKey();
            if(!result.matches("[0-9a-f]{40}|[0-9a-f]{64}"))continue;
            // A pruned/unavailable object is not evidence that its source was applied to this target.
            if(runner.run(repo,"cat-file","-e",result+"^{commit}").code()!=0)continue;
            var ancestor=runner.run(repo,"merge-base","--is-ancestor",result,target);
            if(ancestor.code()==0)applied.addAll(entry.getValue());
            else if(ancestor.code()!=1)throw new AppException(422,"Não foi possível conferir os commits aplicados no histórico do destino.");
        }
        return candidates.stream().filter(commit->!applied.contains(commit.hash())).toList();
    }
}
