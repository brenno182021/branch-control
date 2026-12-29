package br.com.el.branchcontrol;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api")
public class BranchController {
    private final GitService git;
    private final RunService runs;
    private final PlanStore plans;
    private final EnvironmentStore environments;
    public BranchController(GitService git,RunService runs,PlanStore plans,EnvironmentStore environments) {
        this.git=git;this.runs=runs;this.plans=plans;this.environments=environments;
    }
    public record RepositoryRequest(@NotBlank String environmentId) {}
    public record AdminRepositoryRequest(@NotBlank String repositoryPath) {}
    public record SwitchRequest(@NotBlank String environmentId,@NotBlank String targetBranch) {}
    public record PlanRequest(@NotBlank String environmentId,@NotBlank String sourceBranch,@NotBlank String targetBranch,@NotNull LocalDate cutoff) {}
    public record ImportRequest(@NotBlank String environmentId,@NotBlank String targetBranch,@NotBlank @Size(max=2_000_000) String content) {}
    public record SelectionRequest(@NotEmpty @Size(max=500) List<String> selectedHashes,boolean simulation) {}
    @GetMapping("/config") public Map<String,Object> config() {
        return Map.of("defaultRepository","","javaVersion",System.getProperty("java.version"));
    }
    @PostMapping("/admin/repositories/open") public Models.RepositoryView adminOpen(@Valid @RequestBody AdminRepositoryRequest request) {return git.open(request.repositoryPath());}
    @PostMapping("/repositories/open") public Models.RepositoryView open(@Valid @RequestBody RepositoryRequest request,Authentication auth) {
        return environments.open(AuthController.actor(auth),request.environmentId());
    }
    @PostMapping("/repositories/switch") public Models.RepositoryView switchBranch(@Valid @RequestBody SwitchRequest request,Authentication auth) {
        var actor=AuthController.actor(auth);var env=environments.require(actor,request.environmentId(),Permissions.SWITCH);
        environments.branch(actor,env,request.targetBranch(),true);
        git.switchBranch(env.repositoryPath(),request.targetBranch());return environments.open(actor,env.id());
    }
    public record VersionBranchRequest(@NotBlank String environmentId,@NotBlank String branch,
                                       @NotBlank String release,@NotBlank String releaseHead) {}
    private java.util.function.Consumer<GitService.VersionBranchPreview> authorizeVersion(Models.Actor actor, EnvironmentStore.Environment env) {
        return preview -> {
            if (!environments.administrator(actor) && (!EnvironmentStore.allows(env,"refs/heads/"+preview.branch())
                    || !EnvironmentStore.allows(env,preview.release())))
                throw new AppException(403,"A branch da versão ou a release não está autorizada neste ambiente.");
        };
    }
    @PostMapping("/repositories/version-preview") public GitService.VersionBranchPreview versionPreview(@Valid @RequestBody RepositoryRequest request,Authentication auth) {
        var actor=AuthController.actor(auth);var env=environments.require(actor,request.environmentId(),Permissions.FETCH);
        environments.require(actor,env.id(),Permissions.SWITCH);
        environments.require(actor,env.id(),Permissions.APPLY);
        return git.versionBranchPreview(env.repositoryPath(),authorizeVersion(actor,env));
    }
    @PostMapping("/repositories/version") public Models.RepositoryView createVersion(@Valid @RequestBody VersionBranchRequest request,Authentication auth) {
        var actor=AuthController.actor(auth);var env=environments.require(actor,request.environmentId(),Permissions.FETCH);
        environments.require(actor,env.id(),Permissions.SWITCH);
        environments.require(actor,env.id(),Permissions.APPLY);
        git.createVersionBranch(env.repositoryPath(),new GitService.VersionBranchPreview(request.branch(),request.release(),request.releaseHead()),authorizeVersion(actor,env));
        return environments.open(actor,env.id());
    }
    public record PullRequest(@NotBlank String environmentId,@NotBlank String branch) {}
    @PostMapping("/repositories/pull") public Models.RepositoryView pull(@Valid @RequestBody PullRequest request,Authentication auth) {
        var actor=AuthController.actor(auth);var env=environments.require(actor,request.environmentId(),Permissions.FETCH);
        environments.require(actor,request.environmentId(),Permissions.SWITCH);
        environments.branch(actor,env,request.branch(),false);
        git.pull(env.repositoryPath(),request.branch());return environments.open(actor,env.id());
    }
    @PostMapping("/repositories/fetch") public Models.RepositoryView fetch(@Valid @RequestBody RepositoryRequest request,Authentication auth) {
        var actor=AuthController.actor(auth);var env=environments.require(actor,request.environmentId(),Permissions.FETCH);
        git.fetch(env.repositoryPath());return environments.open(actor,env.id());
    }
    @PostMapping("/plans") public Models.Plan plan(@Valid @RequestBody PlanRequest request,Authentication auth) {
        var actor=AuthController.actor(auth);var env=environments.require(actor,request.environmentId(),Permissions.PREPARE);
        environments.branch(actor,env,request.sourceBranch(),false);environments.branch(actor,env,request.targetBranch(),true);
        var plan=git.prepare(env.repositoryPath(),request.sourceBranch(),request.targetBranch(),request.cutoff()).inEnvironment(env.id(),env.revision());
        return plans.save(runs.excludeVerifiedApplications(plan,actor),actor);
    }
    @PostMapping("/plans/import") public Models.Plan importPlan(@Valid @RequestBody ImportRequest request,Authentication auth) {
        var actor=AuthController.actor(auth);var env=environments.require(actor,request.environmentId(),Permissions.PREPARE);
        environments.branch(actor,env,request.targetBranch(),true);
        var plan=git.importText(env.repositoryPath(),request.targetBranch(),request.content());
        environments.branch(actor,env,plan.sourceBranch(),false);
        return plans.save(runs.excludeVerifiedApplications(plan.inEnvironment(env.id(),env.revision()),actor),actor);
    }
    @PostMapping(value="/plans/{id}/export",produces="text/plain;charset=UTF-8")
    public ResponseEntity<String> export(@PathVariable String id,@Valid @RequestBody SelectionRequest request,Authentication auth) {
        var actor=AuthController.actor(auth);var plan=plans.get(id,actor);environments.validatePlan(actor,plan,Permissions.PREPARE);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=commits-cherry-pick.txt").body(git.exportText(plan,request.selectedHashes()));
    }
    @PostMapping("/plans/{id}/runs") public ResponseEntity<Models.RunView> execute(@PathVariable String id,@Valid @RequestBody SelectionRequest request,Authentication auth) {
        var actor=AuthController.actor(auth);
        return ResponseEntity.accepted().body(runs.start(plans.get(id,actor),request.selectedHashes(),request.simulation(),actor));
    }
    @GetMapping("/runs") public List<Models.RunView> history(Authentication auth){return runs.list(AuthController.actor(auth));}
    @GetMapping("/runs/{id}") public Models.RunView run(@PathVariable String id,Authentication auth){return runs.get(id,AuthController.actor(auth));}
    @PostMapping("/runs/{id}/remaining") public Models.Plan remaining(@PathVariable String id,Authentication auth) {
        var actor=AuthController.actor(auth); return plans.save(runs.remaining(id,actor),actor);
    }
    @GetMapping("/runs/{id}/conflicts") public List<RunService.MergeFile> conflicts(@PathVariable String id,Authentication auth) {
        return runs.mergeFiles(id,AuthController.actor(auth));
    }
    @PostMapping("/runs/{id}/combine") public Models.RunView combineConflict(@PathVariable String id,Authentication auth) {
        throw AppException.bad("Os commits são aplicados individualmente. Resolva o conflito atual e continue pela tela.");
    }
    @PostMapping("/plans/{id}/combined-runs") public ResponseEntity<Models.RunView> combinedRun(@PathVariable String id,@Valid @RequestBody SelectionRequest request,Authentication auth) {
        var actor=AuthController.actor(auth);
        if(request.simulation())throw AppException.bad("Use a simulação da seleção antes da aplicação conjunta.");
        // Compatibility with cached clients: always preserve the selected commits individually.
        return ResponseEntity.accepted().body(runs.start(plans.get(id,actor),request.selectedHashes(),false,actor));
    }
    @PostMapping("/runs/{id}/abort") public Models.RunView abortMerge(@PathVariable String id,Authentication auth) {
        return runs.abortMerge(id,AuthController.actor(auth));
    }
    @PostMapping("/runs/{id}/continue") public Models.RunView continueMerge(@PathVariable String id,Authentication auth) {
        return runs.continueMerge(id,AuthController.actor(auth));
    }
    public record MergeRequest(@NotBlank String path,@NotBlank String version,@NotEmpty @Size(max=10000) List<@Pattern(regexp="left|right") String> choices) {}
    public record SequenceSideRequest(@NotBlank @Pattern(regexp="left|right") String side) {}
    @PostMapping("/runs/{id}/accept-sequence") public Models.RunView acceptSequence(@PathVariable String id,@Valid @RequestBody SequenceSideRequest request,Authentication auth) {
        return runs.acceptSequence(id,AuthController.actor(auth),request.side());
    }
    @PostMapping("/runs/{id}/conflicts") public Models.RunView resolveConflict(@PathVariable String id,@Valid @RequestBody MergeRequest request,Authentication auth) {
        return runs.resolveMerge(id,AuthController.actor(auth),new RunService.MergeChoice(request.path(),request.version(),request.choices()));
    }
    public record PushRequest(@NotBlank @Pattern(regexp="[a-f0-9]{40}|[a-f0-9]{64}") String expectedHead) {}
    @GetMapping("/runs/{id}/push-preview") public RunService.PushPreview pushPreview(@PathVariable String id,Authentication auth) {
        return runs.pushPreview(id,AuthController.actor(auth));
    }
    @PostMapping("/runs/{id}/push") public RunService.PushPreview push(@PathVariable String id,@Valid @RequestBody PushRequest request,Authentication auth) {
        return runs.push(id,request.expectedHead(),AuthController.actor(auth));
    }
    @GetMapping(value="/runs/{id}/log",produces="text/plain;charset=UTF-8")
    public ResponseEntity<String> log(@PathVariable String id,Authentication auth) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=branch-control-"+id+".log").body(runs.log(id,AuthController.actor(auth)));
    }
}
