package br.com.el.branchcontrol;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.DependsOn;
import org.springframework.beans.factory.annotation.Autowired;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import static br.com.el.branchcontrol.Models.*;

@Service
@DependsOn("databaseInstanceLease")
public class RunService implements AutoCloseable {
    private static final Actor INTERNAL = new Actor("internal", "interno", Groups.ADM);
    private final GitService git;
    private final Path logDirectory, simulationsDirectory;
    private final ExecutionStore store;
    private final EnvironmentStore environments;
    private final ExecutorService executor = Executors.newFixedThreadPool(2, task -> {
        Thread thread = new Thread(task, "branch-operation"); thread.setDaemon(true); return thread;
    });
    private final ConcurrentMap<String, Execution> runs = new ConcurrentHashMap<>();
    public record StoredExecution(Plan plan, RunView run) {}

    RunService(GitService git, AppProperties properties, ExecutionStore store) { this(git,properties,store,null,null); }
    RunService(GitService git, AppProperties properties, ExecutionStore store, EnvironmentStore environments) { this(git,properties,store,environments,null); }
    @Autowired public RunService(GitService git, AppProperties properties, ExecutionStore store, EnvironmentStore environments,DatabaseInstanceLease lease) {
        this.git = git;
        this.store = store;
        this.environments = environments;
        if(lease!=null)lease.onLoss(executor::shutdownNow);
        logDirectory = Path.of(properties.logDirectory()).toAbsolutePath().normalize();
        simulationsDirectory = logDirectory.resolveSibling("simulations");
        try {
            Files.createDirectories(logDirectory);
            Files.createDirectories(simulationsDirectory);
            for (StoredExecution saved : store.load()) {
                    Execution run = new Execution(saved);
                    runs.put(run.id, run);
                    if (!run.terminal()) run.finish("INTERRUPTED", "Aplicação reiniciada. Confira git status; nenhuma operação foi retomada automaticamente.");
            }
        } catch (IOException | RuntimeException ex) { throw new IllegalStateException("Não foi possível carregar o histórico do PostgreSQL. Confira a conexão com o banco.", ex); }
    }

    // Package-private entry points are used only by local Git fixture tests.
    RunView start(Plan plan, Collection<String> hashes, boolean simulation) { return start(plan, hashes, simulation, INTERNAL); }
    RunView get(String id) { return get(id, INTERNAL); }
    public synchronized RunView start(Plan plan, Collection<String> hashes, boolean simulation, Actor actor) {
        if (!List.of(Groups.USER, Groups.ADM).contains(actor.group())) throw new AppException(403, "Sua conta não pode executar commits.");
        if (environments != null) environments.validatePlan(actor,plan,simulation?Permissions.SIMULATE:Permissions.APPLY);
        List<Commit> selection = git.selected(plan, hashes);
        if (!List.copyOf(hashes).equals(selection.stream().map(Commit::hash).toList())) {
            throw AppException.bad("Envie cada hash uma única vez, na ordem da prévia.");
        }
        if (!simulation) {
            if (!Groups.ADM.equals(actor.group()) && !hasSimulation(plan, selection, actor)) {
                throw new AppException(403, "Simule esta mesma seleção de commits sem erros antes de aplicar.");
            }
            git.validateExecution(plan);
        }
        if (runs.values().stream().filter(run -> !run.terminal()).count() >= 100) throw new AppException(429, "Há muitas operações em andamento. Aguarde.");
        String id = UUID.randomUUID().toString();
        Execution run = new Execution(id, plan, selection, simulation, actor);
        run.persist(); run.log("Execução " + id + " criada."); runs.put(id, run);
        executor.submit(() -> execute(run, selection));
        return run.view(true);
    }

    private boolean hasSimulation(Plan plan, List<Commit> selection, Actor actor) {
        List<String> hashes = selection.stream().map(Commit::hash).toList();
        return runs.values().stream().anyMatch(run -> {
            RunView view = run.view(false);
            return view.simulation() && view.state().equals("COMPLETED") && view.actor().userId().equals(actor.userId())
                    && run.plan.equals(plan) && view.commits().stream().map(CommitProgress::hash).toList().equals(hashes);
        });
    }

    private void execute(Execution run, List<Commit> selection) { execute(run,selection,false); }
    private void execute(Execution run, List<Commit> selection, boolean resumed) {
        ReentrantLock lock = null;
        boolean acquired = false;
        Path sandbox = null;
        try {
            if(environments!=null) environments.validatePlan(run.actor,run.plan,run.simulation?Permissions.SIMULATE:Permissions.APPLY);
            Path repo = git.resolveRepository(run.plan.repositoryPath());
            lock = git.lock(repo);
            if(resumed) { lock.lockInterruptibly(); acquired=true; }
            else acquired = lock.tryLock();
            if (!acquired) { run.finish("FAILED", "Há outra operação em andamento neste repositório."); return; }
            run.state("RUNNING");
            run.log("Responsável: " + run.actor.username() + " / " + run.actor.group());
            run.log("Repositório: " + repo);
            run.log("Origem: " + run.plan.sourceBranch() + " [" + run.plan.sourceHead() + "]");
            run.log("Destino: " + run.plan.targetBranch() + " [" + run.plan.targetHead() + "]");
            run.log("Simulação: " + run.simulation + "; commits selecionados: " + selection.size());
            Path working = repo;
            if (run.simulation) {
                sandbox = simulationsDirectory.resolve(run.id);
                git.runner().require(simulationsDirectory, "clone", "--shared", "--no-checkout", "--", repo.toString(), sandbox.toString());
                git.runner().require(sandbox, "config", "user.name", "Branch Control Simulation");
                git.runner().require(sandbox, "config", "user.email", "simulation@branch-control.invalid");
                git.runner().require(sandbox, "config", "core.hooksPath", simulationsDirectory.resolve("no-hooks").toString());
                git.runner().require(sandbox, "config", "commit.gpgsign", "false");
                git.runner().require(sandbox, "checkout", "--detach", run.plan.targetHead());
                working = sandbox;
                run.log("Simulação em cópia temporária isolada; checkout original preservado.");
            } else if(resumed) validateContinuation(run,run.actor,Permissions.APPLY,true);
            else git.validateExecution(run.plan);
            String expectedHead = resumed ? appliedHead(run) : run.plan.targetHead();
            for (Commit commit : selection) {
                if (!run.simulation) git.validateStep(repo, run.plan.targetBranch(), expectedHead);
                String state = git.pickState(working, commit.hash(), "HEAD");
                run.log(state + ": " + commit.hash() + " | " + commit.message());
                if (!state.equals("PENDING")) { run.progress(commit, state, run.simulation ? "" : expectedHead); continue; }
                var result = run.simulation
                        ? git.runner().run(working, "-c", "color.advice=false", "cherry-pick", "--no-gpg-sign", commit.hash())
                        : git.runner().run(working, "cherry-pick", "--no-gpg-sign", commit.hash());
                result.combined().lines().filter(line -> !line.isBlank())
                        .filter(line -> !run.simulation || !line.stripLeading().startsWith("hint:"))
                        .forEach(run::log);
                if (result.code() != 0) {
                    boolean conflict = !git.operation(working).isEmpty();
                    if (!run.simulation && conflict && !run.automaticSide.isEmpty()) run.automaticResolving=true;
                    run.progress(commit, conflict ? "CONFLICT" : "FAILED", "");
                    run.finish(conflict ? "CONFLICT" : "FAILED", run.simulation
                            ? "Simulação interrompida. A cópia temporária é descartada ao finalizar; o repositório original está preservado. Revise a seleção, a ordem ou as dependências dos commits e simule novamente."
                            : "Execução interrompida por conflito. Resolva os trechos Left/Right na tela e salve cada arquivo. Após salvar o último arquivo, o cherry-pick continua automaticamente. Cancelar pela tela desfaz todos os commits desta execução e restaura o ponto inicial.");
                    if (!run.simulation && conflict && !run.automaticSide.isEmpty()) resolveAutomaticConflicts(run,working,run.actor);
                    return;
                }
                expectedHead = git.runner().require(working, "rev-parse", "HEAD").output().strip();
                run.progress(commit, run.simulation ? "WILL_APPLY" : "APPLIED", run.simulation ? "" : expectedHead);
                run.log((run.simulation ? "VALIDADO: " : "APLICADO: ") + commit.hash() + (run.simulation ? "" : " -> " + expectedHead));
            }
            run.finish("COMPLETED", run.simulation ? "Simulação concluída sem conflitos. HEAD original preservado." : "Aplicação concluída. Nenhum push foi executado.");
        } catch (Exception ex) {
            run.finish("FAILED", ex.getMessage() == null ? "Falha na execução. Confira git status." : ex.getMessage());
        } finally {
            if (sandbox != null) {
                try { removeSandbox(sandbox); }
                catch (IOException ex) {
                    try { run.log("Não foi possível limpar a cópia temporária " + sandbox + ". Remova-a após fechar processos que estejam usando essa pasta."); }
                    catch (RuntimeException ignored) { }
                }
            }
            if (acquired) lock.unlock();
        }
    }

    private void removeSandbox(Path path) throws IOException {
        Path root = path.toAbsolutePath().normalize();
        if (!root.getParent().equals(simulationsDirectory) || !root.getFileName().toString().matches("[a-f0-9-]{36}")) throw new IOException("Pasta temporária inválida.");
        if (Files.exists(root)) try (var files = Files.walk(root)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                if (!Files.isSymbolicLink(file)) file.toFile().setWritable(true);
                Files.delete(file);
            }
        }
    }

    static boolean visible(Actor viewer, Actor owner) {
        return Groups.ADM.equals(viewer.group()) || viewer.userId().equals(owner.userId());
    }
    private Execution require(String id, Actor actor) {
        Execution run = runs.get(id);
        if (run == null || !(environments==null?visible(actor,run.actor):environments.canRead(actor,run.view(false)))) throw new AppException(404, "Execução não encontrada.");
        return run;
    }
    public RunView get(String id, Actor actor) { return require(id, actor).publicView(true); }
    public List<RunView> list(Actor actor) {
        return runs.values().stream().filter(run -> environments==null?visible(actor,run.actor):environments.canRead(actor,run.view(false))).map(run -> run.publicView(false))
                .sorted(Comparator.comparing(RunView::startedAt).reversed()).toList();
    }
    public List<RunView> reports(Actor actor) {
        return runs.values().stream().map(run -> run.view(false)).filter(run -> environments==null?visible(actor,run.actor()):environments.canReport(actor,run))
                .sorted(Comparator.comparing(RunView::startedAt).reversed()).toList();
    }
    public String log(String id, Actor actor) {
        require(id, actor);
        return store.log(id);
    }
    public Plan excludeVerifiedApplications(Plan plan,Actor actor) {
        if(environments!=null)environments.validatePlan(actor,plan,Permissions.PREPARE);
        if(plan.commits().isEmpty())return plan;
        Path repo=git.resolveRepository(plan.repositoryPath());
        Set<String> candidates=plan.commits().stream().map(Commit::hash).collect(java.util.stream.Collectors.toSet());
        Map<String,Set<String>> applications=new HashMap<>();
        Set<String> legacyRecognized=new HashSet<>();
        for(Execution run:runs.values()) {
            if(run.simulation)continue;
            try { if(!Path.of(run.plan.repositoryPath()).toRealPath().equals(repo))continue; }
            catch(IOException ex) { continue; }
            for(CommitProgress progress:run.view(false).commits()) {
                if(!candidates.contains(progress.hash()))continue;
                if(List.of("APPLIED","PRESENT","EQUIVALENT").contains(progress.state())) {
                    if(progress.newHash()!=null && !progress.newHash().isBlank())
                        applications.computeIfAbsent(progress.newHash(),hash->new HashSet<>()).add(progress.hash());
                    else if(List.of("PRESENT","EQUIVALENT").contains(progress.state()))legacyRecognized.add(progress.hash());
                }
            }
        }
        List<Commit> pending=new GitAppliedHistory(git.runner()).pending(repo,plan.targetHead(),plan.commits(),applications);
        // Older skipped results did not retain their target HEAD; recheck them rather than trusting their label.
        Set<String> confirmed=new HashSet<>();
        for(Commit commit:pending)if(legacyRecognized.contains(commit.hash()) && !git.pickState(repo,commit.hash(),plan.targetHead()).equals("PENDING"))confirmed.add(commit.hash());
        pending=pending.stream().filter(commit->!confirmed.contains(commit.hash())).toList();
        return new Plan(plan.id(),plan.repositoryPath(),plan.sourceBranch(),plan.targetBranch(),plan.sourceHead(),plan.targetHead(),
                plan.cutoff(),plan.zoneId(),plan.createdAt(),pending,plan.environmentId(),plan.environmentRevision());
    }
    public record PushPreview(String runId, String remote, String targetBranch, String head) {}
    public record ConflictContext(Path repository, Path file) {}

    private <T> T withIdeConflict(String id,Actor actor,java.util.function.BiFunction<Execution,ConflictContext,T> action) {
        return withMergeConflict(id,actor,true,action);
    }
    private <T> T withMergeConflict(String id,Actor actor,boolean requireFiles,java.util.function.BiFunction<Execution,ConflictContext,T> action) {
        Execution run=ownedRealRun(id,actor);
        if(!List.of("CONFLICT","FAILED","INTERRUPTED").contains(run.view(false).state()))throw AppException.conflict("A execução não possui um conflito real em andamento.");
        Path repo=git.resolveRepository(run.plan.repositoryPath());
        ReentrantLock lock=git.lock(repo);
        if(!lock.tryLock())throw AppException.conflict("Há uma operação em andamento neste repositório.");
        try {
            for(Execution other:runs.values()) {
                if(other.id.equals(run.id) || other.simulation || !List.of("CONFLICT","FAILED","INTERRUPTED").contains(other.view(false).state()) ||
                        other.view(false).commits().stream().noneMatch(c->c.state().equals("CONFLICT")) ||
                        !Instant.parse(other.startedAt).isAfter(Instant.parse(run.startedAt)))continue;
                try {
                    if(Path.of(other.plan.repositoryPath()).toRealPath().equals(repo))
                        throw AppException.conflict("Existe uma execução real em conflito mais recente para este repositório. Selecione a execução atual.");
                }catch(IOException ex){ /* A removed historical checkout cannot own this conflict. */ }
            }
            validateContinuation(run,actor,Permissions.APPLY,false);
            var conflicts=run.view(false).commits().stream().filter(commit->commit.state().equals("CONFLICT")).toList();
            var head=git.runner().run(repo,"rev-parse","--verify","CHERRY_PICK_HEAD");
            if(conflicts.size()!=1 || !git.operation(repo).equals("CHERRY_PICK_HEAD") || head.code()!=0 ||
                    !conflicts.get(0).hash().equals(head.output().strip()))
                throw AppException.conflict("O conflito foi resolvido, cancelado ou alterado. Confira git status no servidor.");
            Path first=null;
            String names=git.runner().require(repo,"diff","--name-only","--diff-filter=U","-z").output();
            if(requireFiles && names.isEmpty())throw AppException.conflict("Não há arquivos pendentes de resolução. Confira git status e finalize o cherry-pick no servidor.");
            for(String name:names.split("\\x00")) {
                if(name.isEmpty())continue;
                Path file=repo.resolve(name).normalize();
                if(!file.startsWith(repo))throw AppException.conflict("O arquivo em conflito está fora do repositório.");
                if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))continue;
                try {
                    Path real=file.toRealPath();
                    if(!real.startsWith(repo))throw AppException.conflict("O arquivo em conflito aponta para fora do repositório.");
                    if(first==null && Files.isRegularFile(real))first=real;
                }catch(IOException ex){throw AppException.conflict("Não foi possível acessar o arquivo em conflito no servidor.");}
            }
            return action.apply(run,new ConflictContext(repo,first));
        }finally{lock.unlock();}
    }
    public record MergeFile(String path, String version, List<MergeText.Hunk> hunks, String unsupported) {}
    public record MergeChoice(String path, String version, List<String> choices) {}
    private static boolean textConflictStages(String stages) {
        List<String> metadata=stages.lines().map(line->line.split("\t",2)[0]).toList();
        return metadata.size()>=2 && metadata.size()<=3
                && metadata.stream().allMatch(line->line.startsWith("100644 ") || line.startsWith("100755 "))
                && metadata.stream().anyMatch(line->line.endsWith(" 2"))
                && metadata.stream().anyMatch(line->line.endsWith(" 3"));
    }
    private Path mergePath(Path repo, String name) {
        Path file=repo.resolve(name).normalize();
        if(!file.startsWith(repo) || file.equals(repo) || name.contains("\\") || file.startsWith(repo.resolve(".git")))
            throw AppException.bad("Caminho de arquivo inválido.");
        for(Path part=file; !part.equals(repo); part=part.getParent())
            if(Files.isSymbolicLink(part)) throw AppException.bad("Links simbólicos devem ser resolvidos na IDE.");
        return file;
    }
    private String mergeContent(Path file) throws IOException {
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || Files.size(file)>2_000_000)
            throw AppException.bad("Arquivo ausente, especial ou maior que 2 MB. Resolva na IDE.");
        String text=Files.readString(file,StandardCharsets.UTF_8);
        if(text.indexOf(0)>=0) throw AppException.bad("Arquivo binário. Resolva na IDE.");
        return text;
    }
    private String mergeVersion(String text) {
        try { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch(java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    public List<MergeFile> mergeFiles(String id, Actor actor) {
        return withMergeConflict(id,actor,false,(run,context)->{
            var files=new ArrayList<MergeFile>();
            for(String name:git.runner().require(context.repository(),"diff","--name-only","--diff-filter=U","-z").output().split("\\x00")) {
                if(name.isEmpty())continue;
                try {
                    String stages=git.runner().require(context.repository(),"--literal-pathspecs","ls-files","--unmerged","--",name).output();
                    if(!textConflictStages(stages))
                        throw AppException.bad("Conflito estrutural ou arquivo especial. Resolva na IDE.");
                    String text=mergeContent(mergePath(context.repository(),name));
                    var hunks=MergeText.parse(text);
                    files.add(new MergeFile(name,mergeVersion(text),hunks,hunks.isEmpty()?"Conflito sem trechos de texto (exclusão, renomeação ou binário). Resolva na IDE.":""));
                } catch(IOException | AppException ex) { files.add(new MergeFile(name,"",List.of(),"Este arquivo precisa ser resolvido na IDE: "+ex.getMessage())); }
            }
            return files;
        });
    }
    public RunView resolveMerge(String id, Actor actor, MergeChoice choice) {
        return withMergeConflict(id,actor,false,(run,context)->{
            Path repo=context.repository();
            var names=Arrays.asList(git.runner().require(repo,"diff","--name-only","--diff-filter=U","-z").output().split("\\x00"));
            if(!names.contains(choice.path()))throw AppException.conflict("O arquivo não está mais em conflito. Atualize a lista.");
            Path file=mergePath(repo,choice.path());
            // Only ordinary text content conflicts can be handled here; other index modes need the IDE.
            String stages=git.runner().require(repo,"--literal-pathspecs","ls-files","--unmerged","--",choice.path()).output();
            if(!textConflictStages(stages))
                throw AppException.bad("Arquivo especial. Resolva na IDE.");
            try {
                String text=mergeContent(file);
                if(!mergeVersion(text).equals(choice.version()))throw AppException.conflict("O arquivo mudou. Atualize os conflitos antes de salvar.");
                String resolved=MergeText.resolve(text,choice.choices());
                run.log("RESOLUÇÃO DE MERGE: "+choice.path()+" / "+choice.choices().stream().map(side->side.equals("right")?"origem (Left na tela)":"destino (Right na tela)").toList()+" por "+actor.username());
                Files.writeString(file,resolved,StandardCharsets.UTF_8);
                git.runner().require(repo,"--literal-pathspecs","add","--",choice.path());
            }catch(IOException ex){throw new AppException(422,"Não foi possível salvar o arquivo. Confira git status.");}
            if(git.runner().require(repo,"diff","--name-only","--diff-filter=U","-z").output().isEmpty()) {
                continueResolvedMerge(run,repo,actor);
            }
            return run.view(true);
        });
    }

    private Plan combinedPlan(Plan original, List<Commit> selection, String targetHead) {
        Path sandbox=simulationsDirectory.resolve(UUID.randomUUID().toString());
        try {
            Commit combined=new CombinedCommitBuilder(git.runner()).build(git.resolveRepository(original.repositoryPath()),sandbox,selection);
            Set<String> selected=selection.stream().map(Commit::hash).collect(java.util.stream.Collectors.toSet());
            var candidates=new ArrayList<Commit>();candidates.add(combined);
            original.commits().stream().filter(c->!selected.contains(c.hash())).forEach(candidates::add);
            return new Plan(UUID.randomUUID().toString(),original.repositoryPath(),original.sourceBranch(),original.targetBranch(),original.sourceHead(),
                    targetHead,original.cutoff(),original.zoneId(),Instant.now().toString(),List.copyOf(candidates),original.environmentId(),original.environmentRevision());
        } catch(IOException ex) { throw new AppException(422,"Não foi possível preparar a aplicação conjunta. O checkout original foi preservado."); }
        finally { try { removeSandbox(sandbox); } catch(IOException ex) { /* Does not undo a successfully prepared object. */ } }
    }
    private RunView queueCombined(Plan plan, Actor actor, String originalRun) {
        String id=UUID.randomUUID().toString();
        List<Commit> selection=List.of(plan.commits().get(0));
        Execution combined=new Execution(id,plan,selection,false,actor);
        combined.persist();combined.log("APLICAÇÃO ÚNICA: a mensagem original do primeiro commit selecionado foi preservada.");
        if(originalRun!=null)combined.log("Execução anterior: "+originalRun+". Commits anteriores aplicados foram preservados.");
        runs.put(id,combined);
        combined.state("RUNNING");
        executor.submit(()->execute(combined,selection,true));
        return combined.view(true);
    }
    public RunView combineConflict(String id, Actor actor) {
        return withMergeConflict(id,actor,false,(run,context)->{
            Set<String> pending=new LinkedHashSet<>();
            run.view(false).commits().stream().filter(c->List.of("CONFLICT","PENDING").contains(c.state())).forEach(c->pending.add(c.hash()));
            List<Commit> selection=run.plan.commits().stream().filter(c->pending.contains(c.hash())).toList();
            if(selection.size()<2)throw AppException.bad("Há apenas um commit pendente; os conflitos dele já aparecem juntos na tela.");
            // Prepare completely before discarding the current in-progress resolution.
            Set<String> resolved=run.view(false).commits().stream().filter(c->List.of("APPLIED","PRESENT","EQUIVALENT").contains(c.state())).map(CommitProgress::hash).collect(java.util.stream.Collectors.toSet());
            Plan plan=combinedPlan(continued(run,run.plan.commits().stream().filter(c->!resolved.contains(c.hash())).toList()),selection,appliedHead(run));
            validateContinuation(run,actor,Permissions.APPLY,false);
            var head=git.runner().require(context.repository(),"rev-parse","CHERRY_PICK_HEAD").output().strip();
            if(!pending.contains(head))throw AppException.conflict("O cherry-pick ativo mudou. Atualize a execução.");
            git.runner().require(context.repository(),"cherry-pick","--abort");
            for(Commit commit:selection)run.progress(commit,"PENDING","");
            run.finish("INTERRUPTED","Os commits pendentes foram transferidos para uma aplicação conjunta por "+actor.username()+". As resoluções não salvas do commit atual foram descartadas; os commits anteriores aplicados foram preservados.");
            return queueCombined(plan,actor,run.id);
        });
    }
    public RunView startCombined(Plan plan, Collection<String> hashes, Actor actor) {
        if(!List.of(Groups.USER,Groups.ADM).contains(actor.group()))throw new AppException(403,"Sua conta não pode executar commits.");
        if(environments!=null)environments.validatePlan(actor,plan,Permissions.APPLY);
        List<Commit> selection=git.selected(plan,hashes);
        if(!List.copyOf(hashes).equals(selection.stream().map(Commit::hash).toList()))throw AppException.bad("Envie os hashes uma única vez, na ordem da prévia.");
        if(!Groups.ADM.equals(actor.group()) && !hasSimulation(plan,selection,actor))throw new AppException(403,"Simule a mesma seleção antes de aplicar.");
        Path repo=git.resolveRepository(plan.repositoryPath());ReentrantLock lock=git.lock(repo);
        if(!lock.tryLock())throw AppException.conflict("Há uma operação em andamento neste repositório.");
        try {
            git.validateExecution(plan);
            Plan combined;
            try {
                combined=combinedPlan(plan,selection,plan.targetHead());
            } catch (AppException ex) {
                String id=UUID.randomUUID().toString();
                Execution failed=new Execution(id,plan,selection,false,actor);
                failed.persist();runs.put(id,failed);
                failed.log("PREPARACAO_CONJUNTA_FALHOU: "+ex.getMessage());
                failed.finish("FAILED","A preparação do commit único falhou. Nenhum commit foi aplicado ao destino. Confira os detalhes acima ou use a aplicação individual para resolver os conflitos na tela.");
                return failed.view(true);
            }
            git.validateExecution(plan);
            return queueCombined(combined,actor,null);
        } finally { lock.unlock(); }
    }

    public RunView abortMerge(String id, Actor actor) {
        return withMergeConflict(id,actor,false,(run,context)->{
            run.automaticSide="";
            run.log("CANCELAMENTO SOLICITADO: abortar o cherry-pick e restaurar o início da execução "+run.plan.targetHead()+" por "+actor.username());
            var result=git.runner().run(context.repository(),"cherry-pick","--abort");
            result.combined().lines().filter(line->!line.isBlank()).forEach(run::log);
            if(result.code()!=0 || !git.operation(context.repository()).isEmpty())
                throw new AppException(422,"Não foi possível cancelar o cherry-pick. Confira o log e o estado do Git.");
            validateContinuation(run,actor,Permissions.APPLY,false);
            try {
                // Continuation validation above rejects another branch or commits made outside this run.
                git.runner().require(context.repository(),"reset","--hard",run.plan.targetHead());
            } catch(RuntimeException ex) {
                run.finish("FAILED","O cherry-pick foi abortado, mas não foi possível restaurar o início da execução. Confira o estado do repositório. Nenhum push está autorizado por esta execução.");
                throw ex;
            }
            Set<String> selected=run.view(false).commits().stream().map(CommitProgress::hash).collect(java.util.stream.Collectors.toSet());
            for(Commit commit:run.plan.commits())if(selected.contains(commit.hash()))run.progress(commit,"PENDING","");
            run.finish("INTERRUPTED","Execução cancelada por "+actor.username()+". Todos os commits aplicados nesta execução foram desfeitos e a branch foi restaurada para "+run.plan.targetHead()+". As resoluções foram descartadas. Esta execução não permite push.");
            return run.view(true);
        });
    }

    public RunView continueMerge(String id, Actor actor) {
        return withMergeConflict(id,actor,false,(run,context)->{
            if(!git.runner().require(context.repository(),"diff","--name-only","--diff-filter=U","-z").output().isEmpty())
                throw AppException.conflict("Ainda existem arquivos em conflito. Resolva e salve todos os arquivos antes de continuar.");
            continueResolvedMerge(run,context.repository(),actor);
            return run.view(true);
        });
    }

    public RunView acceptSequence(String id, Actor actor, String side) {
        if (!List.of("left","right").contains(side)) throw AppException.bad("Selecione Left ou Right.");
        return withMergeConflict(id,actor,false,(run,context)->{
            run.automaticSide=side;
            run.automaticResolving=true;
            run.log("RESOLUÇÃO DA SEQUÊNCIA: "+(side.equals("right")?"receber origem (Left na tela)":"manter destino (Right na tela)")+" por "+actor.username()+". Textos preservam os trechos sem conflito; binários e conflitos estruturais usam a versão integral do lado escolhido. Commits separados. A escolha termina ao concluir ou interromper a execução.");
            run.state("RUNNING");
            executor.submit(()->{
                ReentrantLock lock=git.lock(context.repository());lock.lock();
                try { resolveAutomaticConflicts(run,context.repository(),actor); }
                finally { lock.unlock(); }
            });
            return run.view(true);
        });
    }

    private void resolveAutomaticConflicts(Execution run, Path repo, Actor actor) {
        String side=run.automaticSide;
        run.automaticResolving=true;
        try {
            run.state("CONFLICT");
            RunView updated=withMergeConflict(run.id,actor,false,(current,context)->{
                new AutomaticConflictResolver(git.runner()).resolve(repo,side,run::log);
                if(!git.runner().require(repo,"diff","--name-only","--diff-filter=U","-z").output().isEmpty())
                    throw AppException.conflict("Ainda existem arquivos não resolvidos neste commit. Confira os nomes no log.");
                continueResolvedMerge(run,repo,actor);
                return run.view(true);
            });
            if(!List.of("RUNNING","COMPLETED").contains(updated.state()))
                throw AppException.conflict("A continuação falhou. Confira o log antes de retomar.");
        } catch(RuntimeException ex) {
            run.automaticSide="";
            String state="FAILED";
            try { if(git.operation(repo).equals("CHERRY_PICK_HEAD"))state="CONFLICT"; } catch(RuntimeException ignored) { }
            run.finish(state,"Resolução automática interrompida: "+ex.getMessage());
        } finally {
            run.automaticResolving=false;
        }
    }

    private void continueResolvedMerge(Execution run, Path repo, Actor actor) {
        validateContinuation(run,actor,Permissions.APPLY,false);
        var conflict=run.view(false).commits().stream().filter(c->c.state().equals("CONFLICT")).findFirst().orElseThrow();
        var commit=run.plan.commits().stream().filter(c->c.hash().equals(conflict.hash())).findFirst().orElseThrow();
        run.log("CONTINUAÇÃO AUTOMÁTICA: git cherry-pick --continue por "+actor.username());
        try {
            // Disables the interactive commit editor, including editors configured in the repository.
            var result=git.runner().run(repo,Map.of("GIT_EDITOR","true"),"-c","core.editor=true","cherry-pick","--continue","--no-gpg-sign");
            result.combined().lines().filter(line->!line.isBlank()).forEach(run::log);
            if(result.code()!=0) {
                // Accepting Left everywhere may leave an empty changeset. Keep an empty commit
                // so the explicit resolution is recorded and the original hash remains traceable.
                if(!git.runner().require(repo,"diff","--name-only","--diff-filter=U","-z").output().isEmpty()
                        || git.runner().run(repo,"diff","--cached","--quiet").code()!=0
                        || !git.operation(repo).equals("CHERRY_PICK_HEAD"))
                    throw new AppException(422,"O Git não conseguiu continuar o cherry-pick. Confira o log.");
                git.runner().require(repo,Map.of("GIT_EDITOR","true"),"commit","--allow-empty","--no-edit","--no-gpg-sign");
                run.log("Resolução sem alterações: commit vazio registrado para manter a rastreabilidade.");
            }
            String head=git.runner().require(repo,"rev-parse","HEAD").output().strip();
            if(!git.operation(repo).isEmpty())throw AppException.conflict("O Git ainda possui uma operação pendente após continuar. Confira o log.");
            run.progress(commit,"APPLIED",head);
            run.log("APLICADO APÓS MERGE: "+commit.hash()+" -> "+head);
            Set<String> pending=new HashSet<>();
            run.view(false).commits().stream().filter(c->c.state().equals("PENDING")).forEach(c->pending.add(c.hash()));
            List<Commit> remaining=run.plan.commits().stream().filter(c->pending.contains(c.hash())).toList();
            if(remaining.isEmpty())run.finish("COMPLETED","Aplicação concluída após resolução dos conflitos. Nenhum push foi executado.");
            else {
                run.state("RUNNING");
                executor.submit(()->execute(run,remaining,true));
            }
        } catch(RuntimeException ex) {
            String state="FAILED";
            try { if(git.operation(repo).equals("CHERRY_PICK_HEAD"))state="CONFLICT"; }
            catch(RuntimeException ignored) { }
            run.finish(state,"Falha ao continuar automaticamente: "+ex.getMessage()+". Corrija a causa informada no log e use Continuar cherry-pick na tela.");
        }
    }

    public LocalIdeService.Options ideOptions(String id,Actor actor,LocalIdeService ide) {
        return withIdeConflict(id,actor,(run,context)->ide.options(context));
    }
    public void openIde(String id,Actor actor,String selected,LocalIdeService ide) {
        withIdeConflict(id,actor,(run,context)->{
            if(!List.of("intellij","eclipse","vscode").contains(selected))throw AppException.bad("Selecione uma IDE disponível.");
            run.log("IDE SOLICITADA: "+selected+" por "+actor.username());
            try {
                ide.open(selected,context);
                run.log("IDE: solicitação de abertura enviada para "+selected+" na sessão do servidor.");
            }catch(RuntimeException ex){
                run.log("IDE: abertura não confirmada para "+selected+". Confira a configuração e a sessão do servidor.");
                throw ex;
            }
            return null;
        });
    }

    private Execution ownedRealRun(String id, Actor actor) {
        Execution run = require(id, actor);
        if (!visible(actor, run.actor)) throw new AppException(404,"Execução não encontrada.");
        if (run.simulation || !run.terminal()) throw AppException.conflict("Aguarde uma execução real terminar.");
        return run;
    }
    private String appliedHead(Execution run) {
        String head = run.plan.targetHead();
        for (CommitProgress commit : run.view(false).commits()) if (commit.state().equals("APPLIED")) head = commit.newHash();
        return head;
    }
    private Plan continued(Execution run, List<Commit> commits) {
        Plan p = run.plan;
        return new Plan(UUID.randomUUID().toString(),p.repositoryPath(),p.sourceBranch(),p.targetBranch(),p.sourceHead(),
                appliedHead(run),p.cutoff(),p.zoneId(),Instant.now().toString(),List.copyOf(commits),p.environmentId(),p.environmentRevision());
    }
    private void validateContinuation(Execution run, Actor actor, String permission, boolean clean) {
        if(environments!=null) environments.validatePlan(actor,run.plan,permission);
        var view = git.open(run.plan.repositoryPath());
        if (!view.currentBranch().equals(run.plan.targetBranch()) || !view.head().equals(appliedHead(run)))
            throw AppException.conflict("A branch ou o HEAD mudou depois da execução. Gere uma nova lista.");
        if(clean && (view.dirtyTracked() || !view.operation().isEmpty()))
            throw AppException.conflict("Guarde as alterações e finalize operações Git antes do push.");
    }
    public Plan remaining(String id, Actor actor) {
        Execution run = ownedRealRun(id,actor);
        Path repo = git.resolveRepository(run.plan.repositoryPath());
        ReentrantLock lock = git.lock(repo);
        if(!lock.tryLock()) throw AppException.conflict("Há uma operação em andamento neste repositório.");
        try {
            validateContinuation(run,actor,Permissions.PREPARE,false);
            Set<String> resolved = new HashSet<>();
            for(CommitProgress commit:run.view(false).commits())
                if(List.of("APPLIED","PRESENT","EQUIVALENT").contains(commit.state())) resolved.add(commit.hash());
            return continued(run,run.plan.commits().stream().filter(commit->!resolved.contains(commit.hash())).toList());
        } finally { lock.unlock(); }
    }
    private PushPreview validatePush(Execution run, Actor actor) {
        var view = run.view(false);
        if (!view.state().equals("COMPLETED") || view.commits().stream().noneMatch(commit->commit.state().equals("APPLIED")))
            throw AppException.conflict("O push exige uma aplicação concluída com commits aplicados.");
        validateContinuation(run,actor,Permissions.APPLY,true);
        Path repo = git.resolveRepository(run.plan.repositoryPath());
        // Validate presence without returning credential-bearing remote URLs.
        if(git.runner().run(repo,"remote","get-url","--push","origin").code()!=0)
            throw AppException.conflict("Configure o remoto origin antes do push.");
        return new PushPreview(run.id,"origin",run.plan.targetBranch(),appliedHead(run));
    }
    public PushPreview pushPreview(String id, Actor actor) {
        Execution run=ownedRealRun(id,actor);
        ReentrantLock lock=git.lock(git.resolveRepository(run.plan.repositoryPath()));
        if(!lock.tryLock()) throw AppException.conflict("Há uma operação em andamento neste repositório.");
        try { return validatePush(run,actor); } finally { lock.unlock(); }
    }
    public PushPreview push(String id, String expectedHead, Actor actor) {
        Execution run=ownedRealRun(id,actor);
        Path repo=git.resolveRepository(run.plan.repositoryPath());
        ReentrantLock lock=git.lock(repo);
        if(!lock.tryLock()) throw AppException.conflict("Há uma operação em andamento neste repositório.");
        try {
            PushPreview preview=validatePush(run,actor);
            if(!preview.head().equals(expectedHead)) throw AppException.conflict("O HEAD confirmado não corresponde à execução.");
            run.log("PUSH SOLICITADO: origin / "+preview.targetBranch()+" ["+preview.head()+"] por "+actor.username());
            try {
                git.runner().require(repo,"-c","push.followTags=false","push","--porcelain","--no-follow-tags",
                        "--recurse-submodules=no","--","origin",preview.head()+":refs/heads/"+preview.targetBranch());
                run.log("PUSH CONCLUÍDO: origin / "+preview.targetBranch()+" ["+preview.head()+"]");
                return preview;
            } catch(RuntimeException ex) {
                run.log("PUSH FALHOU: origin / "+preview.targetBranch()+". Confira o remoto antes de tentar novamente.");
                throw new AppException(ex instanceof AppException app?app.status():422,"Push não confirmado. Confira o remoto origin e suas permissões antes de tentar novamente.");
            }
        } finally { lock.unlock(); }
    }
    @Override @PreDestroy public void close() { executor.shutdownNow(); }

    private final class Execution {
        final String id;
        final Plan plan;
        final Actor actor;
        final boolean simulation;
        final Path logPath;
        final String startedAt;
        final String environmentName;
        private String state, finishedAt;
        private volatile String automaticSide="";
        private volatile boolean automaticResolving;
        private final List<CommitProgress> commits = new ArrayList<>();
        private final List<String> lines = new ArrayList<>();
        Execution(String id, Plan plan, List<Commit> selection, boolean simulation, Actor actor) {
            this.id = id; this.plan = plan; this.actor = actor; this.simulation = simulation;
            environmentName=environments==null?"":environments.name(plan.environmentId());
            logPath = logDirectory.resolve(id + ".log"); startedAt = Instant.now().toString(); state = "QUEUED"; finishedAt = "";
            for (Commit commit : selection) commits.add(new CommitProgress(commit.hash(), commit.message(), "PENDING", ""));
        }
        Execution(StoredExecution snapshot) {
            RunView saved = snapshot.run(); id = saved.id(); plan = snapshot.plan(); actor = saved.actor();
            simulation = saved.simulation(); logPath = logDirectory.resolve(id + ".log"); startedAt = saved.startedAt();
            state = saved.state(); finishedAt = saved.finishedAt(); commits.addAll(saved.commits());
            environmentName=saved.environmentName()==null?"Histórico legado":saved.environmentName();
            lines.addAll(store.tail(id));
        }
        synchronized void persist() {
            store.save(new StoredExecution(plan, view(false)));
        }
        synchronized void state(String value) { state = value; if(value.equals("RUNNING"))finishedAt=""; persist(); }
        synchronized void progress(Commit commit, String value, String newHash) {
            for (int i = 0; i < commits.size(); i++) if (commits.get(i).hash().equals(commit.hash())) {
                commits.set(i, new CommitProgress(commit.hash(), commit.message(), value, newHash)); persist(); return;
            }
        }
        synchronized void log(String message) {
            String line = "[" + Instant.now() + "] " + message;
            try { Files.writeString(logPath, line + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND); }
            catch (IOException ex) { throw new AppException(500, "Não foi possível gravar o log. Confira o estado do Git."); }
            store.appendLog(id, line);
            lines.add(line); if (lines.size() > 2000) lines.remove(0);
        }
        synchronized void finish(String value, String message) {
            if(!value.equals("CONFLICT")) automaticSide="";
            state = value; finishedAt = Instant.now().toString();
            try { log(message); persist(); }
            catch (RuntimeException ex) { lines.add("Falha ao gravar: " + ex.getMessage()); state = "FAILED"; }
        }
        synchronized boolean terminal() { return !List.of("QUEUED", "RUNNING").contains(state); }
        synchronized RunView view(boolean includeLines) {
            return new RunView(id, state, simulation, plan.repositoryPath(), plan.sourceBranch(), plan.targetBranch(),
                    startedAt, finishedAt, logPath.toString(), List.copyOf(commits), includeLines ? List.copyOf(lines) : List.of(), actor, plan.id(),plan.environmentId(),environmentName);
        }
        synchronized RunView publicView(boolean includeLines) {
            RunView value=view(includeLines);
            if(!automaticResolving)return value;
            return new RunView(value.id(),"RUNNING",value.simulation(),value.repositoryPath(),value.sourceBranch(),value.targetBranch(),
                    value.startedAt(),"",value.logPath(),value.commits(),value.lines(),value.actor(),value.planId(),value.environmentId(),value.environmentName());
        }
    }
}
