package ly.anoma.hex.speech;

import java.util.Arrays;

class DevPlusCleanup {
    private native boolean loadModel(String path, boolean half);
    private native String runModel(String text, String terms, boolean faster, boolean casual);
    private native void unloadModel();

    public static void main(String[] args) {
        System.load(args[0]);
        var api = new DevPlusCleanup();
        if (Boolean.getBoolean("benchmark")) {
            api.benchmark(args[1]);
            return;
        }
        long start = System.nanoTime();
        if (api.loadModel(args[1]+"/missing", false)) throw new AssertionError();
        if (!api.loadModel(args[1], Boolean.getBoolean("half"))) throw new AssertionError("Model did not load");
        System.out.println("Model loaded in "+(System.nanoTime()-start)/1000000+" ms");
        for (boolean faster : new boolean[]{false,true}) {
            for (String input : new String[]{
              "We can, uh, ship today.",
              "Send the report on Tuesday, no wait, Wednesday.",
              "Keep useState and --no-verify unchanged.",
              "Do not send this to Anika.",
              "Um, so, I, I wanted to ask if you could, uh, send that email.",
              "The price is twenty five dollars.\n\nPlease call at two thirty.",
              "We can meet at five no wait six o'clock.",
              "Please email anika at example dot com.",
              "Café 🤔 — Alex",
              "I think we should go to the store tomorrow. ".repeat(32)+"Keep endmarker."}) {
                start = System.nanoTime();
                String output = api.runModel(input,"Anika\nAlex\nuseState\n--no-verify",faster,false);
                if (output == null || output.isBlank()) throw new AssertionError(input);
                if (input.contains("Tuesday") && !output.equals("Send the report on Wednesday.")) throw new AssertionError(output);
                if (input.startsWith("Do not") && !output.equals(input)) throw new AssertionError(output);
                if (input.contains("endmarker") && !output.contains("endmarker")) throw new AssertionError(output);
                System.out.println((faster?"Parakeet ":"Whisper ")+(System.nanoTime()-start)/1000000+" ms "+(input.length()>200?output.substring(output.length()-38):output));
            }
        }
        api.unloadModel();
        if (api.runModel("test","",false,true)!=null) throw new AssertionError();
    }

    // Include tokenization, vocabulary protection, JNI and rendering.
    private void benchmark(String folder) {
        long load = System.nanoTime();
        if (!loadModel(folder, Boolean.getBoolean("half"))) throw new AssertionError("load failed");
        System.out.printf("load %.1f ms%n", (System.nanoTime()-load)/1e6);
        String[] cases = {
            "Send the report on Tuesday, no wait, Wednesday.",
            "Um, so, I, I wanted to ask if you could, uh, send that email to Anika. Do not send it before two thirty.",
            "Please check the budget and send me the updated numbers before tomorrow. ".repeat(6)
        };
        for (String input : cases) {
            long[] samples = new long[21];
            String first = null;
            for (int i = -3; i < samples.length; ++i) {
                long start = System.nanoTime();
                String output = runModel(input, "Anika", false, false);
                if (i >= 0) samples[i] = System.nanoTime()-start;
                if (output == null || output.isBlank() || (first != null && !first.equals(output)))
                    throw new AssertionError("missing or unstable cleanup");
                first = output;
            }
            Arrays.sort(samples);
            System.out.printf("%d chars p50 %.2f ms p95 %.2f ms%n", input.length(), samples[10]/1e6, samples[19]/1e6);
        }
        unloadModel();
    }
}
