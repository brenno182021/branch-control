package br.com.el.branchcontrol;

import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;

@Component
public class IdeLauncher {
    @FunctionalInterface interface Starter { void start(List<String> command, Path directory) throws IOException; }
    private final BooleanSupplier desktop;
    private final Starter starter;

    public IdeLauncher() {
        this(()->interactiveWindows(System.getProperty("os.name"),System.getenv("SESSIONNAME")),(command,directory)->{
            Process process=new ProcessBuilder(command).directory(directory.toFile())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            process.getOutputStream().close();
        });
    }
    IdeLauncher(BooleanSupplier desktop,Starter starter) { this.desktop=desktop;this.starter=starter; }
    static boolean interactiveWindows(String os,String session) {
        return os!=null && os.startsWith("Windows") && session!=null &&
                (session.equalsIgnoreCase("Console") || session.regionMatches(true,0,"RDP-",0,4));
    }
    public boolean interactive() { return desktop.getAsBoolean(); }
    public void launch(List<String> command,Path repository) {
        if(!interactive())throw new AppException(503,"A abertura de IDE exige uma sessão de área de trabalho no servidor Windows.");
        try { starter.start(List.copyOf(command),repository); }
        catch(IOException ex) { throw new AppException(422,"Não foi possível solicitar a abertura da IDE. Confira a instalação e a sessão do servidor."); }
    }
}
