package br.com.el.branchcontrol;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** Resolves each unmerged index path, retaining automatically merged text where available. */
final class AutomaticConflictResolver {
    private final GitRunner runner;
    private record Resolution(String name, String text, boolean delete) {}
    AutomaticConflictResolver(GitRunner runner) { this.runner=runner; }

    void resolve(Path repo, String side, Consumer<String> log) {
        if(!List.of("left","right").contains(side))throw AppException.bad("Lado inválido.");
        int selected=side.equals("right")?3:2; // Git stages: 2=destination, 3=incoming origin.
        List<Resolution> resolutions=new ArrayList<>();
        String paths=runner.require(repo,"diff","--name-only","--diff-filter=U","-z").output();
        for(String name:new LinkedHashSet<>(Arrays.asList(paths.split("\u0000")))) {
            if(name.isEmpty())continue;
            try {
                Path file=checkedPath(repo,name);
                Map<Integer,String> modes=new HashMap<>();
                String entries=runner.require(repo,"--literal-pathspecs","ls-files","--unmerged","-z","--",name).output();
                for(String entry:entries.split("\u0000")) {
                    if(entry.isEmpty())continue;
                    String[] fields=entry.substring(0,entry.indexOf('\t')).split(" ");
                    modes.put(Integer.parseInt(fields[2]),fields[0]);
                }
                if(modes.isEmpty())throw AppException.conflict("O conflito mudou. Atualize a execução.");
                if(modes.values().stream().anyMatch(mode->!List.of("100644","100755").contains(mode)))
                    throw AppException.conflict("Link simbólico, submódulo ou modo de arquivo não suportado. Resolva este arquivo na IDE.");
                boolean delete=!modes.containsKey(selected);
                String text=null;
                if(!delete && modes.containsKey(2) && modes.containsKey(3) && Files.isRegularFile(file) && Files.size(file)<=2_000_000) {
                    try {
                        String content=Files.readString(file,StandardCharsets.UTF_8);
                        if(content.indexOf(0)<0) {
                            var hunks=MergeText.parse(content);
                            if(!hunks.isEmpty())text=MergeText.resolve(content,Collections.nCopies(hunks.size(),side));
                        }
                    } catch(CharacterCodingException binary) { /* Select the exact index version below. */ }
                }
                resolutions.add(new Resolution(name,text,delete));
            } catch(IOException | RuntimeException ex) {
                throw AppException.conflict("Arquivo "+name+": "+ex.getMessage());
            }
        }
        // Validate every path before changing the checkout, then resolve and stage the entire commit.
        for(Resolution resolution:resolutions) {
            try {
                Path file=checkedPath(repo,resolution.name());
                if(resolution.delete())runner.require(repo,"--literal-pathspecs","rm","-f","--",resolution.name());
                else {
                    if(resolution.text()!=null)Files.writeString(file,resolution.text(),StandardCharsets.UTF_8);
                    else runner.require(repo,"--literal-pathspecs","checkout",selected==3?"--theirs":"--ours","--",resolution.name());
                    runner.require(repo,"--literal-pathspecs","add","--",resolution.name());
                }
                log.accept("RESOLUÇÃO AUTOMÁTICA: "+resolution.name()+" / "+(selected==3?"receber origem (Left na tela)":"manter destino (Right na tela)")
                        +(resolution.delete()?" / exclusão confirmada":resolution.text()==null?" / versão integral do arquivo":" / somente trechos em conflito"));
            } catch(IOException | RuntimeException ex) { throw AppException.conflict("Arquivo "+resolution.name()+": "+ex.getMessage()); }
        }
    }

    private static Path checkedPath(Path repo,String name) {
        Path file=repo.resolve(name).normalize();
        if(!file.startsWith(repo) || file.equals(repo) || name.contains("\\") || file.startsWith(repo.resolve(".git")))
            throw AppException.bad("Caminho inválido.");
        for(Path part=file;!part.equals(repo);part=part.getParent())
            if(Files.isSymbolicLink(part))throw AppException.bad("Link simbólico deve ser resolvido na IDE.");
        return file;
    }
}
