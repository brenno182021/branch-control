package br.com.el.branchcontrol;

import org.springframework.stereotype.Service;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

@Service
public class LocalIdeService {
    public record Ide(String id,String label) {}
    public record Options(boolean available,List<Ide> ides) {
        static Options unavailable() { return new Options(false,List.of()); }
    }
    private final IdeProperties properties;
    private final IdeLauncher launcher;
    public LocalIdeService(IdeProperties properties,IdeLauncher launcher) { this.properties=properties;this.launcher=launcher; }
    public boolean enabled() { return properties.enabled() && launcher.interactive(); }
    public Options options(RunService.ConflictContext context) {
        if(!enabled())return Options.unavailable();
        List<Ide> choices=new ArrayList<>();
        for(var ide:List.of(new Ide("intellij","IntelliJ IDEA"),new Ide("eclipse","Eclipse"),new Ide("vscode","VS Code")))
            if(!command(ide.id(),context).isEmpty())choices.add(ide);
        return new Options(!choices.isEmpty(),List.copyOf(choices));
    }
    public void open(String ide,RunService.ConflictContext context) {
        if(!enabled())throw new AppException(503,"A abertura de IDE não está habilitada numa sessão interativa do servidor.");
        List<String> command=command(ide,context);
        if(command.isEmpty())throw AppException.bad("Selecione uma IDE instalada e configurada no servidor para este conflito.");
        launcher.launch(command,context.repository());
    }
    private List<String> command(String ide,RunService.ConflictContext context) {
        Path executable=switch(ide==null?"":ide) {
            case "intellij" -> executable(properties.intellijPath(),Set.of("idea64.exe","idea.exe"));
            case "vscode" -> executable(properties.vscodePath(),Set.of("code.exe"));
            case "eclipse" -> executable(properties.eclipsePath(),Set.of("eclipse.exe"));
            default -> null;
        };
        if(executable==null)return List.of();
        List<String> result=new ArrayList<>();result.add(executable.toString());
        switch(ide) {
            case "intellij" -> result.add(context.repository().toString());
            case "vscode" -> {
                result.addAll(List.of("--reuse-window",context.repository().toString()));
                if(context.file()!=null)result.addAll(List.of("--goto",context.file().toString()));
            }
            case "eclipse" -> {
                if(context.file()==null)return List.of();
                if(properties.eclipseWorkspace()!=null && !properties.eclipseWorkspace().isBlank()) {
                    Path workspace=existingAbsolute(properties.eclipseWorkspace(),true);
                    if(workspace==null)return List.of();
                    result.addAll(List.of("-data",workspace.toString()));
                }
                result.addAll(List.of("--launcher.openFile",context.file().toString()));
            }
        }
        return List.copyOf(result);
    }
    private static Path executable(String value,Set<String> names) {
        Path path=existingAbsolute(value,false);
        return path!=null && names.contains(path.getFileName().toString().toLowerCase(Locale.ROOT))?path:null;
    }
    private static Path existingAbsolute(String value,boolean directory) {
        if(value==null || value.isBlank())return null;
        try {
            Path path=Path.of(value);
            if(!path.isAbsolute())return null;
            path=path.toRealPath();
            return (directory?Files.isDirectory(path):Files.isRegularFile(path))?path:null;
        }catch(IOException|InvalidPathException|SecurityException ex){return null;}
    }
}
