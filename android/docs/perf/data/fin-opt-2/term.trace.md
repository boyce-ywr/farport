trace window: 5736 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     104.6     1.29     2.25
traversal                                                73      68.8     0.94     1.26
draw-VRI[MainActivity]                                   73      68.2     0.93     1.25
Record View#draw()                                       73      64.7     0.89     1.20
AndroidOwner:draw                                        73      63.6     0.87     1.17
input                                                    81      24.2     0.30     0.66
VRI[MainActivity]                                        81      24.0     0.30     0.64
AndroidOwner:onTouch                                     96      19.3     0.20     0.71
animation                                                73      11.1     0.15     0.34
postAndWait                                              73       3.0     0.04     0.06
deliverInputEvent src=0x# eventTimeNano=# id=0xcf2f2      1       1.1     1.14     1.14
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
ViewPostImeInputStage id=0xcf2f2af0                       1       0.8     0.80     0.80
deliverInputEvent src=0x# eventTimeNano=# id=0xd#         3       0.7     0.22     0.22
ViewPostImeInputStage id=0xd#                             3       0.6     0.20     0.21
deliverInputEvent src=0x# eventTimeNano=# id=0xce59e      1       0.6     0.60     0.60
deliverInputEvent src=0x# eventTimeNano=# id=0xff#d       2       0.6     0.29     0.31
ViewPostImeInputStage id=0xce59ef86                       1       0.6     0.58     0.58
deliverInputEvent src=0x# eventTimeNano=# id=0xe4c4e      1       0.6     0.57     0.57
deliverInputEvent src=0x# eventTimeNano=# id=0xda#        1       0.6     0.56     0.56
ViewPostImeInputStage id=0xe4c4edfc                       1       0.6     0.55     0.55
deliverInputEvent src=0x# eventTimeNano=# id=0xfb9b2      1       0.5     0.55     0.55
ViewPostImeInputStage id=0xda#                            1       0.5     0.54     0.54
ViewPostImeInputStage id=0xff#d                           2       0.5     0.27     0.29
ViewPostImeInputStage id=0xfb9b24c5                       1       0.5     0.53     0.53
deliverInputEvent src=0x# eventTimeNano=# id=0xc66f1      1       0.4     0.41     0.41
Choreographer#onVsync                                    81       0.4     0.00     0.06
deliverInputEvent src=0x# eventTimeNano=# id=0xd0b#c      1       0.4     0.38     0.38
deliverInputEvent src=0x# eventTimeNano=# id=0xeb#        1       0.4     0.38     0.38
deliverInputEvent src=0x# eventTimeNano=# id=0xef5e#      1       0.4     0.37     0.37
deliverInputEvent src=0x# eventTimeNano=# id=0xcec3c      1       0.4     0.37     0.37
ViewPostImeInputStage id=0xeb#                            1       0.4     0.36     0.36
deliverInputEvent src=0x# eventTimeNano=# id=0xd3fd2      1       0.4     0.36     0.36
deliverInputEvent src=0x# eventTimeNano=# id=0xd6c#       1       0.4     0.36     0.36
ViewPostImeInputStage id=0xd0b#cc                         1       0.4     0.35     0.35
ViewPostImeInputStage id=0xc66f18c0                       1       0.4     0.35     0.35
ViewPostImeInputStage id=0xef5e#                          1       0.3     0.35     0.35
ViewPostImeInputStage id=0xcec3c1db                       1       0.3     0.34     0.34
deliverInputEvent src=0x# eventTimeNano=# id=0xcc14c      1       0.3     0.34     0.34
deliverInputEvent src=0x# eventTimeNano=# id=0xf55e6      1       0.3     0.34     0.34

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               73     410.4     5.62    45.34
Drawing  0.00  0.00 #.00 #.00                            73     404.7     5.54    45.15
eglSwapBuffersWithDamageKHR                              73     360.5     4.94    42.00
egl::Surface::swapWithDamage                             73     360.1     4.93    41.99
WindowSurfaceVk::swapImpl                                73     359.8     4.93    41.99
WindowSurfaceVk::present                                 73     359.7     4.93    41.98
QueuePresentKHR                                          73     356.8     4.89    41.94
flush commands                                           73      17.5     0.24     2.83
~GraphicBuffer                                           73      14.6     0.20     0.36
freeBuffer                                               73      14.5     0.20     0.36
reportMetricsWithPresentTime                             73      10.5     0.14     9.72
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    146      10.0     0.07     2.61
queueBuffer                                             146       8.7     0.06     0.14
FillRectOp                                              438       3.7     0.01     2.52
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          73       3.3     0.04     0.06
ContextVk::flushAndSubmitCommands                       146       3.2     0.02     0.06
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    146       2.3     0.02     0.06
PathStencilCoverOp                                      146       2.1     0.01     0.04
Renderer::flushRenderPassCommands                       146       2.1     0.01     0.04
AtlasTextOp                                             292       1.9     0.01     0.03
RenderPassCommandBufferHelper::flushToPrimary           146       1.9     0.01     0.04
syncFrameState                                           73       1.7     0.02     0.03
SecondaryCommandBuffer::executeCommands                 219       1.5     0.01     0.04
prepareTree                                              73       1.4     0.02     0.03
GetPhysicalDeviceSurfaceCapabilitiesKHR                 219       1.2     0.01     0.01
FramebufferVk::clear                                    219       1.2     0.01     0.03
Clear                                                   146       1.2     0.01     0.04
importBuffer                                             73       1.1     0.01     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                219       1.1     0.00     0.01
Acquire Swap Image Before Swap                           73       1.0     0.01     0.10
query                                                  1679       0.9     0.00     0.00
AcquireNextImageKHR                                      73       0.9     0.01     0.10
Renderer::flushOutsideRPCommands                         73       0.8     0.01     0.03
CommandQueue::submitCommands                            146       0.7     0.00     0.02
CircularRRectOp                                         292       0.7     0.00     0.02
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     73       0.7     0.01     0.09
DrawAtlasPathOp                                         146       0.6     0.00     0.02
egl::Surface::prepareSwap                               146       0.5     0.00     0.01
CommandQueue::queueSubmit                               146       0.5     0.00     0.01
dumpingMemoryStatistics                                  73       0.4     0.01     0.02
