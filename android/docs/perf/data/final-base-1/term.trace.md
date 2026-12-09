trace window: 5734 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     105.5     1.30     2.29
traversal                                                73      69.6     0.95     1.24
draw-VRI[MainActivity]                                   73      69.0     0.94     1.22
Record View#draw()                                       73      65.4     0.90     1.17
AndroidOwner:draw                                        73      64.3     0.88     1.14
input                                                    81      24.1     0.30     0.70
VRI[MainActivity]                                        81      23.9     0.30     0.67
AndroidOwner:onTouch                                     96      19.3     0.20     0.72
animation                                                73      11.4     0.16     0.37
postAndWait                                              73       3.0     0.04     0.06
deliverInputEvent src=0x# eventTimeNano=# id=0xd#d        1       1.1     1.11     1.11
Choreographer#scheduleVsyncLocked                        82       0.9     0.01     0.01
ViewPostImeInputStage id=0xd#d                            1       0.8     0.81     0.81
deliverInputEvent src=0x# eventTimeNano=# id=0xe#b8b      1       0.6     0.60     0.60
deliverInputEvent src=0x# eventTimeNano=# id=0xeda#f      1       0.6     0.59     0.59
deliverInputEvent src=0x# eventTimeNano=# id=0xc#e08      1       0.6     0.58     0.58
ViewPostImeInputStage id=0xe#b8b                          1       0.6     0.58     0.58
ViewPostImeInputStage id=0xeda#f                          1       0.6     0.57     0.57
ViewPostImeInputStage id=0xc#e08b                         1       0.6     0.56     0.56
deliverInputEvent src=0x# eventTimeNano=# id=0xf#baf      1       0.5     0.54     0.54
ViewPostImeInputStage id=0xf#bafc                         1       0.5     0.53     0.53
deliverInputEvent src=0x# eventTimeNano=# id=0xf#         2       0.5     0.24     0.25
deliverInputEvent src=0x# eventTimeNano=# id=0xd#         2       0.5     0.23     0.24
ViewPostImeInputStage id=0xf#                             2       0.4     0.22     0.23
ViewPostImeInputStage id=0xd#                             2       0.4     0.21     0.22
deliverInputEvent src=0x# eventTimeNano=# id=0xf5ef#      1       0.4     0.42     0.42
Choreographer#onVsync                                    81       0.4     0.00     0.05
deliverInputEvent src=0x# eventTimeNano=# id=0xefcec      1       0.4     0.37     0.37
ViewPostImeInputStage id=0xf5ef#                          1       0.4     0.36     0.36
deliverInputEvent src=0x# eventTimeNano=# id=0xe39af      1       0.4     0.36     0.36
deliverInputEvent src=0x# eventTimeNano=# id=0xf#de1      1       0.4     0.35     0.35
ViewPostImeInputStage id=0xefcec9d8                       1       0.3     0.34     0.34
deliverInputEvent src=0x# eventTimeNano=# id=0xdf3b0      1       0.3     0.34     0.34
deliverInputEvent src=0x# eventTimeNano=# id=0xc#c0c      1       0.3     0.34     0.34
ViewPostImeInputStage id=0xf#de1e                         1       0.3     0.34     0.34
deliverInputEvent src=0x# eventTimeNano=# id=0xee2be      1       0.3     0.33     0.33
deliverInputEvent src=0x# eventTimeNano=# id=0xf7bd3      1       0.3     0.33     0.33
deliverInputEvent src=0x# eventTimeNano=# id=0xd18d2      1       0.3     0.33     0.33
deliverInputEvent src=0x# eventTimeNano=# id=0xdf#fd      1       0.3     0.33     0.33
deliverInputEvent src=0x# eventTimeNano=# id=0xd8e#       1       0.3     0.33     0.33

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               73     424.8     5.82    45.65
Drawing  0.00  0.00 #.00 #.00                            73     418.9     5.74    45.43
eglSwapBuffersWithDamageKHR                              73     373.8     5.12    42.24
egl::Surface::swapWithDamage                             73     373.4     5.11    42.23
WindowSurfaceVk::swapImpl                                73     373.1     5.11    42.23
WindowSurfaceVk::present                                 73     373.0     5.11    42.22
QueuePresentKHR                                          73     370.0     5.07    42.18
flush commands                                           73      17.9     0.25     2.89
~GraphicBuffer                                           73      15.1     0.21     0.28
freeBuffer                                               73      15.0     0.21     0.28
reportMetricsWithPresentTime                             73      10.8     0.15    10.05
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    146      10.2     0.07     2.66
queueBuffer                                             146       8.8     0.06     0.15
FillRectOp                                              438       3.8     0.01     2.56
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          73       3.4     0.05     0.06
ContextVk::flushAndSubmitCommands                       146       3.3     0.02     0.05
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    146       2.3     0.02     0.06
PathStencilCoverOp                                      146       2.3     0.02     0.04
Renderer::flushRenderPassCommands                       146       2.1     0.01     0.04
AtlasTextOp                                             292       2.0     0.01     0.04
RenderPassCommandBufferHelper::flushToPrimary           146       2.0     0.01     0.04
importBuffer                                             73       1.8     0.02     0.62
syncFrameState                                           73       1.7     0.02     0.04
SecondaryCommandBuffer::executeCommands                 219       1.5     0.01     0.03
prepareTree                                              73       1.5     0.02     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 219       1.2     0.01     0.01
GetPhysicalDeviceSurfaceCapabilities2KHR                219       1.0     0.00     0.01
FramebufferVk::clear                                    219       1.0     0.00     0.03
Acquire Swap Image Before Swap                           73       1.0     0.01     0.12
Clear                                                   146       1.0     0.01     0.03
query                                                  1679       1.0     0.00     0.00
AcquireNextImageKHR                                      73       0.9     0.01     0.12
CommandQueue::submitCommands                            146       0.7     0.01     0.03
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     73       0.7     0.01     0.11
CircularRRectOp                                         292       0.7     0.00     0.02
Renderer::flushOutsideRPCommands                         73       0.6     0.01     0.03
DrawAtlasPathOp                                         146       0.6     0.00     0.01
egl::Surface::prepareSwap                               146       0.6     0.00     0.01
CommandQueue::queueSubmit                               146       0.5     0.00     0.03
dumpingMemoryStatistics                                  73       0.4     0.01     0.02
