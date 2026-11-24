import { mount, signal, View } from "nsh";
import { TabBar } from "nsh/mobile";
import { BatchInventoryPage, initTablePage } from "./src/table-page";
import { ProvisionPage, initProvisionPage } from "./src/provision-page";
import { bindTheme, usePalette } from "./src/ui";

/** 两个页签：0 批量入库、1 批量配网（与旧版一致）。 */
const tab = signal(0);

let themeBound = false;

function App() {
  if (!themeBound) {
    themeBound = true;
    bindTheme();
  }
  const c = usePalette();
  return (
    <View style={{ flex: 1, backgroundColor: c.bg }}>
      <View style={{ flex: 1 }}>
        <If when={tab() === 0}>
          <BatchInventoryPage />
        </If>
        <If when={tab() === 1}>
          <ProvisionPage />
        </If>
      </View>
      <TabBar
        items={[
          { title: "批量入库", icon: "ic_tab_inventory" },
          { title: "批量配网", icon: "ic_tab_network" },
        ]}
        selectedIndex={tab()}
        onChange={(event) => tab.set(event.index)}
      />
    </View>
  );
}

void initTablePage();
void initProvisionPage();
mount(App);
