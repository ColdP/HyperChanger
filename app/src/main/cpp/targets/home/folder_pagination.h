// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once

#include <array>
#include <cstdint>

extern "C" {
void folder_page_height();
void folder_page_grid();
void folder_page_layout();
void folder_page_first_geometry();
void folder_page_leading_geometry();
void folder_page_trailing_geometry();
void folder_page_initial_extent();
void folder_page_extent();
void folder_page_first_index();
void folder_page_refresh_index();
void folder_page_visible_rows();
void folder_page_drag_rows();
void folder_page_hit_cell();
void folder_page_edge_lines();
void folder_page_shrink();
void folder_page_scroll_to_item();
void folder_page_close_alignment();
void folder_page_drag_edge();
void folder_page_drag_step();
void folder_page_drag_duration();
}

namespace folder_pagination {

struct PatchSite {
    uintptr_t offset;
    std::array<uint32_t, 5> preimage;
    void (*entry)();
    const char *label;
};

// libapp.so from Launcher 8.01.02.9239. Each window starts eight bytes
// before the instruction replaced by its corresponding Dart AOT leaf.
inline constexpr PatchSite kSites[]{
    {0x931c18, {0x36000040, 0xf8407003, 0xf81e83a3, 0xeb03005f, 0x540008c1}, folder_page_height, "Folder paging height"},
    {0x147d888, {0xf9417c84, 0x97f07aa2, 0x9143c361, 0xf9418021, 0xaa1603e2}, folder_page_grid, "Folder paging grid"},
    {0x172eee0, {0xd100c1ef, 0x6e201c00, 0xfc433041, 0xfc417022, 0xf8407020}, folder_page_layout, "Folder paging layout"},
    {0xf9375c, {0xaa0003e3, 0x1400002c, 0xf85e83a0, 0xf8407001, 0xb40084a1}, folder_page_first_geometry, "Folder paging first geometry"},
    {0xf93bf4, {0xaa0003e2, 0x1400002e, 0xaa0203e1, 0xf85e83a0, 0xf8407002}, folder_page_leading_geometry, "Folder paging leading geometry"},
    {0xf94190, {0x94238cfb, 0x1400002d, 0xaa0203e1, 0xf85e83a0, 0xf8407002}, folder_page_trailing_geometry, "Folder paging trailing geometry"},
    {0xf93960, {0x91000440, 0xfc40f080, 0xfc41f081, 0x1e613802, 0x9e620001}, folder_page_initial_extent, "Folder paging initial extent"},
    {0xf94604, {0x97fff4b7, 0x4ea01c04, 0xfc5803a3, 0xfc5883a2, 0xfc1783a4}, folder_page_extent, "Folder paging extent"},
    {0x9349e4, {0x6b16003f, 0x540004c0, 0xf85f83a0, 0xfc43b000, 0xfc407021}, folder_page_first_index, "Folder paging first index"},
    {0x934360, {0x6b16003f, 0x540019a0, 0xf85f83a0, 0xfc43b000, 0xfc407021}, folder_page_refresh_index, "Folder paging refresh index"},
    {0x9348bc, {0x944c2d50, 0x93417c01, 0xd28000d0, 0x9b107c20, 0xf85f83a2}, folder_page_visible_rows, "Folder paging visible rows"},
    {0xbb1ac4, {0x944238ce, 0x93417c01, 0xd28000d0, 0x9b107c20, 0xf85e83a2}, folder_page_drag_rows, "Folder paging drag rows"},
    {0x147d374, {0xfc5c83a1, 0x1e603822, 0xfc5b83a0, 0x1e602841, 0xfc5c03a2}, folder_page_hit_cell, "Folder paging hit cell"},
    {0xbbf05c, {0xaa0f03fd, 0xd100c1ef, 0xaa0203e0, 0xf81e83a2, 0xaa0103e2}, folder_page_edge_lines, "Folder paging edge lines"},
    {0x9333e0, {0x54000c40, 0x97ffe4ea, 0xf81e83a0, 0xf9403f40, 0xf9542000}, folder_page_shrink, "Folder paging shrink"},
    {0x17b284c, {0xf8407022, 0x9e620041, 0x1e620824, 0xfc1d03a4, 0xf9403f40}, folder_page_scroll_to_item, "Folder paging scroll to item"},
    {0x19e4ad4, {0xf9402f60, 0x97fe322b, 0xf9403f40, 0xf95bc400, 0xf9402370}, folder_page_close_alignment, "Folder paging close alignment"},
    {0xbb12ec, {0xfc5e83a0, 0x1e613802, 0xf85f83a0, 0xfc45b000, 0x1e623801}, folder_page_drag_edge, "Folder paging drag edge"},
    {0x1a2c84c, {0x6b16005f, 0x54000900, 0x9e620060, 0xfc407041, 0x1e612802}, folder_page_drag_step, "Folder paging drag step"},
    {0x1a2c8e0, {0xaa0003e2, 0x91422b63, 0xf9472c63, 0x97fd724d, 0xaa0003e1}, folder_page_drag_duration, "Folder paging drag duration"},
};

} // namespace folder_pagination
