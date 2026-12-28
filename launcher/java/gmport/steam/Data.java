package gmport.steam;

import android.content.Context;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.loader.ResourcesLoader;
import android.content.res.loader.ResourcesProvider;
import android.os.ParcelFileDescriptor;
import java.io.File;

/** The engine opens its data as assets, so the downloaded game is added to the app's assets. */
public final class Data {
    private static Resources with;                               // kept: the engine holds on to its asset manager

    /** When the library will not load: said by the game's own process. */
    public static String broken(Context c) {
        return "The game does not start. Prepare it again in the settings.";
    }

    public static synchronized AssetManager assets(Context c) {
        if (with == null) try (ParcelFileDescriptor f = ParcelFileDescriptor.open(new File(c.getFilesDir(), "game.zip"), ParcelFileDescriptor.MODE_READ_ONLY)) {
            ResourcesLoader l = new ResourcesLoader();
            l.addProvider(ResourcesProvider.loadFromApk(f));
            Resources r = c.getApplicationContext().createConfigurationContext(new Configuration()).getResources();
            r.addLoaders(l);
            with = r;
        } catch (Exception e) {
            android.util.Log.e("islets", "game data", e);
            return c.getAssets();
        }
        return with.getAssets();
    }
}